# Capture for Light Phone III

Speak a thought or type a note. Capture transcribes English on your phone, keeps a local draft and appends the text to a Notion page you choose when you tap **Send**. Recording and writing work offline.

**[Download Capture](https://github.com/ethanrackleff/light-capture/releases/latest)** · [Install on your LP3](#install-on-your-lp3) · [Connect Notion](#connect-notion) · [Watch the demo](docs/Capture-demo.mp4)

<p align="center">
  <a href="docs/Capture-demo.mp4"><img src="docs/demo.gif" width="360" alt="Capture recording, transcribing and sending a sample note, then sending two drafts"></a>
</p>

<p align="center"><a href="docs/Capture-demo.mp4">Watch the silent demo</a> · 25 seconds · Light SDK preview with sample notes</p>

## Install on your LP3

You'll need a computer with a browser, a USB data cable and a Light Phone III running **LightOS 610 or later**. Capture is an independent community tool. You install it through the phone's Tool Manager. No coding or Android Studio required.

**Download these three files on your computer.** Leave the APK intact.

| File | Where it goes |
| --- | --- |
| [Capture.apk](https://github.com/ethanrackleff/light-capture/releases/latest/download/Capture.apk) | The app, including the offline speech model |
| [Capture-developer-key.txt](https://github.com/ethanrackleff/light-capture/releases/latest/download/Capture-developer-key.txt) | Public signing fingerprint for Tool Manager |
| [Capture-Setup.html](https://github.com/ethanrackleff/light-capture/releases/latest/download/Capture-Setup.html) | Open locally on your computer to pair Notion |

1. In the [Light dashboard](https://dashboard.thelightphone.com/), select your phone and enable **Developer Mode**.
2. Plug your LP3 into the computer. On the phone, open **Settings → Developer → Tool Manager** and leave it open.
3. On your computer, type the **entire address shown on the phone** into Chrome, including the port. Enter the current pairing code from the phone. If it changes, use the new one.
4. In the browser, open **Developer → Developer Keys**. Check that the text file matches the fingerprint below, then upload `Capture-developer-key.txt` once. **This trusts any tool signed with this key**, including future builds. Only add keys you trust.
5. Open **Developer → Upload Tools**. Choose `Capture.apk` and wait for installation to finish. Exit Tool Manager on the phone and open **Capture** in your Toolbox.

<details>
<summary>Verify the developer fingerprint and downloads</summary>

The public signing certificate's SHA-256 fingerprint is the full line below.

```text
55DBCF772DCD095B8F0F230862A29A582516AB44244295C33D7507F86E94681F
```

The [release checksums](https://github.com/ethanrackleff/light-capture/releases/latest/download/SHA256SUMS) cover the downloaded files. On macOS, place the files and `SHA256SUMS` in the same directory and run `shasum -a 256 -c SHA256SUMS` there. The APK file hash differs from the certificate fingerprint above.

[Light's official installation guide](https://github.com/lightphone/light-sdk/blob/main/docs/sideloading/README.md)

</details>

## Connect Notion

**You control the destination.** Capture appends notes to the bottom of one page. It never reads your workspace or syncs changes back to the phone. You can skip setup and keep drafts locally.

### 1. Choose a page

On your computer, create a blank **page** in Notion, for example *Phone notes*. Use a regular page with no subpages to keep access narrow. Leave it private. Open **Share → Copy link**. Double-click the downloaded `Capture-Setup.html` and paste the link into the page field.

### 2. Give Capture permission to add notes

1. Open the [Notion developer portal](https://app.notion.com/developers/connections). Check the workspace selector first. Choose the workspace that owns your page.
2. Choose **New connection**, name it **Capture** and select an internal connection with **API token** authentication.
3. In **Configuration**, enable **Insert content** only. Leave read, update, comment and user access off. Save the changes.
4. Under **Content access → Edit access**, select just the page you created and save. Alternatively, on that page choose **••• → Connections → Add connections → Capture**.
5. Copy the connection's **API token** into the second field in Capture Setup. Use the local file you downloaded. Check that its address starts with `file:` before pasting.

### 3. Scan once and send a test

1. On the LP3, choose **Capture → Connect Notion → Scan code**. If you have drafts, open the [Notion settings screen](docs/setup.png) using the gear in the top right instead. Allow camera access.
2. On the computer, click **Show QR Code**. Point your phone at the screen. Once Capture saves the connection, close the setup file and clear the token from your clipboard.
3. Tap the pencil, type *Hello from my Light Phone*, tap **Save**, then **Send**. Open the chosen page. You should see a heading with the creation date and time, followed by the note. This first send verifies access.

**Treat the QR code like a password.** The setup file runs offline and generates the code locally. The code contains your page ID and token. Don't screenshot, share or record it. Hiding the code does not revoke the token. If it leaks, rotate it in Notion and scan a fresh code.

## Screenshots

| Capture | Recording | Note |
| :---: | :---: | :---: |
| ![Microphone and pencil on the home screen](docs/home.png) | ![Recording with an elapsed timer and a tap-to-stop control](docs/recording.png) | ![A sample transcript ready to edit or send](docs/note.png) |

| Drafts | Edit drafts | Sent |
| :---: | :---: | :---: |
| ![Saved notes and the bottom Edit button](docs/drafts.png) | ![Drafts with a delete button on the left and send arrow on the right](docs/edit.png) | ![The Sent to Notion confirmation](docs/sent.png) |

The screenshots and [silent video walkthrough](docs/Capture-demo.mp4) use a Light Phone III-sized Compose preview of Capture with sample notes. Recording and delivery are simulated. No live Notion credentials or personal notes are shown.

## Everyday use

- **Record** — Tap the microphone, wait for **Recording**, speak in English for up to three minutes and tap to stop. The first transcription can take longer while Capture prepares the model. Empty recordings create no draft.
- **Write or edit** — Tap the pencil, type and tap **Save**. Tap a note's text to correct it. Going back keeps the draft on the phone.
- **Send later** — Open **Drafts → Edit**. Tap the **→** beside each note you want to send. They go in order. Tap **×** to delete one after confirmation. Tap **Done** to leave edit mode.
- **Change pages** — Open the gear and tap **Replace** to scan a new setup code. **Disconnect** removes the saved page and token from the phone while keeping drafts. Revoke access separately in Notion.

### Privacy and recovery

Audio stays in memory on the phone during transcription. Capture saves only nonempty text drafts in app-private storage. The page ID and token are encrypted using Android Keystore. On **Send**, Capture sends the text and creation time directly to [Notion](https://developers.notion.com/reference/patch-block-children) over HTTPS. There is no Capture server, analytics or audio upload.

Confirmed delivery removes the draft from the phone. Failed sends leave it available. If Notion doesn't confirm delivery, **check the page before retrying** to avoid duplicates. Capture never retries by itself. Uninstalling can erase unsent drafts.

### Troubleshooting

| What happened | What to try |
| --- | --- |
| Tool Manager won't open | Check LightOS and Developer Mode. Use a data cable, leave Tool Manager open and enter the exact current address and code. Allow local network access in your browser if prompted. |
| APK rejected | Confirm the fingerprint, package signature and version. Use the same signing key for updates. Save your drafts before considering removal. |
| Can't create a Notion connection | Check your selected workspace and ask its owner about [connection permissions](https://www.notion.com/help/create-integrations-with-the-notion-api). |
| The scanner won't accept the code | Scan a fresh Capture Setup code. A raw token or a Notion page link alone won't work. |
| The first send fails | Check connectivity, the page link, workspace, **Insert content** and **Content access**. If you changed the token, use **Replace**. |
| Upgrading from Inbox or Capture 0.5.x | Install over the previous version with the same signing key. Existing drafts stay local. Pair once more with the page link and token. Earlier versions saved only the token. |

## Build from source

Most people only need the [release downloads](https://github.com/ethanrackleff/light-capture/releases/latest). The [Kotlin app](tool/src/main/kotlin/dev/rackleff/inbox) uses [Light SDK 0.4.8](https://github.com/lightphone/light-sdk/tree/18f7a348894666d300b413fdd96f77cf19b5e508). The SDK modules, plugin, lint rules and Gradle wrapper are included. The original package ID, `dev.rackleff.inbox`, preserves upgrade compatibility.

On macOS install Android Studio, JDK 17 or newer, Android SDK Platform 36, Build Tools 36.0.0, NDK 28.2.13676358, CMake 3.22.1 with Ninja, Python 3 and curl. Set `ANDROID_HOME`, `ANDROID_NDK_HOME` and `JAVA_HOME` if necessary. From the repository root run

```sh
./build.command
```

The script downloads and verifies [whisper.cpp 1.9.6](https://github.com/ggml-org/whisper.cpp/releases/tag/v1.9.6) and [Whisper base.en Q5_1](https://huggingface.co/ggerganov/whisper.cpp/blob/main/ggml-base.en-q5_1.bin), builds ARM64 native code, runs the unit tests and checks the signed APK. The first run also needs access to Gradle repositories and JitPack. Find the APK and matching public fingerprint in `build/`. Keep your own `.signing/` directory private and backed up. A locally signed build has a different key from the published APK.

Test the offline QR helper with `node scripts/check-pairing.mjs`. For the offline speech checks, run `bash scripts/check-speech.sh` after preparing the model. For the optional native Mac pairing window, run `sh pair.command` with Apple's Command Line Tools installed.

[MIT license](LICENSE) · [Light SDK license](LICENSE-light-sdk) · [Dependency notices](tool/src/main/assets/licenses) · [Offline setup source and QR license](Capture-Setup.html)
