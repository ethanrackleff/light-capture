#!/bin/bash
set -euo pipefail
cd "$(dirname "$0")/.."
studio="/Applications/Android Studio.app/Contents"
export JAVA_HOME="${JAVA_HOME:-/opt/homebrew/opt/openjdk@17}"
kotlin="${KOTLIN_HOME:-$studio/plugins/Kotlin/kotlinc}"
export PATH="$JAVA_HOME/bin:$PATH"
python3 scripts/speech.py --offline --host
sample=build/inbox-deps/whisper.cpp-1.9.6/samples/jfk.wav
cp="$kotlin/lib/kotlinx-coroutines-core-jvm.jar:$kotlin/lib/kotlin-stdlib.jar"
bash "$kotlin/bin/kotlinc" -J-XX:ActiveProcessorCount=2 -classpath "$cp" -jvm-target 17 \
    tool/src/main/kotlin/dev/rackleff/inbox/Speech.kt scripts/CheckSpeech.kt -d build/check-speech.jar
java -Xmx160m -Djava.library.path="$PWD/build/speech-host" \
    -cp "$cp:build/check-speech.jar" CheckSpeechKt "$sample"
