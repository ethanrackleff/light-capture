"""Prepare Inbox's offline Whisper model and build its JNI library on macOS."""
import argparse
from hashlib import sha256
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import subprocess
import tarfile
from tempfile import TemporaryDirectory

ROOT = Path(__file__).resolve().parents[1]
MAIN = ROOT / "tool/src/main"
CACHE = ROOT / "build/inbox-deps"
SDK = Path(os.environ.get("ANDROID_HOME", Path.home() / "Library/Android/sdk"))
NDK = Path(os.environ.get("ANDROID_NDK_HOME", SDK / "ndk/28.2.13676358"))
VERSION = "1.9.6"
SOURCE = f"whisper.cpp-{VERSION}"
SOURCE_URL = f"https://github.com/ggml-org/whisper.cpp/archive/refs/tags/v{VERSION}.tar.gz"
# Published by Homebrew in the whisper.cpp formula.
SOURCE_HASH = "7ab15dc88022d2425ad94dcffd8abbf1b6d7018089b4e48d6b40780738e0b445"
MODEL = "ggml-base.en-q5_1.bin"
MODEL_URL = f"https://huggingface.co/ggerganov/whisper.cpp/resolve/main/{MODEL}"
MODEL_HASH = "4baf70dd0d7c4247ba2b81fafd9c01005ac77c2f9ef064e00dcf195d0e2fdd2f"


def artifact(name, url, expected, offline):
    path = CACHE / name
    with TemporaryDirectory(dir=CACHE) as temp:
        candidate = path
        if not path.is_file():
            if offline:
                raise SystemExit(f"Offline build needs {path}")
            candidate = Path(temp) / name
            subprocess.run(["curl", "--fail", "--retry", "3", "--location", "--proto", "=https",
                            "--proto-redir", "=https", "--connect-timeout", "15",
                            "--output", str(candidate), url], check=True)
        digest = sha256()
        with candidate.open("rb") as data:
            for block in iter(lambda: data.read(1024 * 1024), b""):
                digest.update(block)
        if digest.hexdigest() != expected:
            raise SystemExit(f"Incorrect SHA-256 for {name}. Use the original from {url}")
        if candidate != path:
            candidate.replace(path)
    return path


def extract_source(archive):
    source = CACHE / SOURCE
    if (source / "CMakeLists.txt").is_file():
        return source
    with TemporaryDirectory(dir=CACHE) as temp, tarfile.open(archive, "r:gz") as package:
        for item in package:
            name = PurePosixPath(item.name)
            if not name.parts or name.parts[0] != SOURCE or ".." in name.parts:
                raise SystemExit(f"Unexpected path in {archive.name}")
            if item.isfile():  # Skip symlinks and special files, including in example projects.
                dest = Path(temp) / name
                dest.parent.mkdir(parents=True, exist_ok=True)
                with package.extractfile(item) as data, dest.open("wb") as out:
                    shutil.copyfileobj(data, out)
        (Path(temp) / SOURCE).rename(source)
    return source


def build(host, source):
    out = ROOT / "build" / ("speech-host" if host else "speech-arm64")
    cmake = SDK / "cmake/3.22.1/bin/cmake"
    if not cmake.is_file():
        cmake = Path(shutil.which("cmake") or "cmake")
    config = [cmake, "-S", MAIN / "cpp", "-B", out, "-G", "Ninja",
              "-DCMAKE_BUILD_TYPE=Release", f"-DWHISPER_SRC={source}"]
    if cmake.with_name("ninja").is_file():
        config.append(f"-DCMAKE_MAKE_PROGRAM={cmake.with_name('ninja')}")
    if host:
        headers = Path(os.environ.get("JAVA_HOME", "/opt/homebrew/opt/openjdk@17")) / "include"
        if not (headers / "jni.h").is_file():
            raise SystemExit("Set JAVA_HOME to a macOS JDK with JNI headers for host tests.")
        config.append(f"-DJAVA_HEADERS={headers}")
    else:
        config.extend([f"-DCMAKE_TOOLCHAIN_FILE={NDK}/build/cmake/android.toolchain.cmake",
                       "-DANDROID_ABI=arm64-v8a", "-DANDROID_PLATFORM=android-34",
                       "-DANDROID_STL=c++_static"])
    # Keep the bundled libraries from picking up Inbox's Git revision as their own.
    subprocess.run(config, check=True, env={**os.environ, "GIT_CEILING_DIRECTORIES": str(ROOT)})
    subprocess.run([cmake, "--build", out, "--target", "inbox", "--parallel", "2"], check=True)
    return out / ("libinbox.dylib" if host else "libinbox.so")


def prepare():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--offline", action="store_true", help="use only verified cached files")
    parser.add_argument("--host", action="store_true", help="only build the macOS test library")
    args = parser.parse_args()
    CACHE.mkdir(parents=True, exist_ok=True)
    source = extract_source(artifact(SOURCE + ".tar.gz", SOURCE_URL, SOURCE_HASH, args.offline))
    if args.host:
        print(build(True, source))
        return
    model = artifact(MODEL, MODEL_URL, MODEL_HASH, args.offline)
    library = build(False, source)
    readelf = NDK / "toolchains/llvm/prebuilt/darwin-x86_64/bin/llvm-readelf"
    deps = subprocess.check_output([readelf, "-d", library], text=True)
    system = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so", "libz.so"}
    for name in re.findall(r"Shared library: \[([^\]]+)\]", deps):
        if name not in system:
            raise SystemExit(f"Non-system dependency in {library}: {name}")
    # Both outputs are generated. Replace the previous engine only after a successful build.
    for file, dest in [(library, MAIN / "jniLibs/arm64-v8a"), (model, MAIN / "assets/speech")]:
        dest.parent.mkdir(parents=True, exist_ok=True)
        with TemporaryDirectory(dir=dest.parent) as tmp:
            staged = Path(tmp) / "new"
            staged.mkdir()
            if file == model:
                # LightContext.readAsset loads each asset fully into the managed heap.
                with model.open("rb") as stream:
                    for i, chunk in enumerate(iter(lambda: stream.read(4 * 1024 * 1024), b"")):
                        (staged / f"part-{i:03d}.bin").write_bytes(chunk)
                (staged / "size.txt").write_text(str(model.stat().st_size), encoding="ascii")
            else:
                shutil.copyfile(file, staged / file.name)
            if dest.exists():
                dest.rename(Path(tmp) / "old")
            staged.rename(dest)
    print("Prepared ARM64 Whisper and the offline English model.")


if __name__ == "__main__":
    prepare()
