# Bastion

Check a workstation’s disk space or GPU memory from an Android phone, then open a shell on that same host.

**[Install Android app](#install-android)** · **[Download host agent](https://github.com/djcapps/Bastion/releases)**

<p>
  <img src="docs/media/phone-host.png" alt="Live storage on the paired demo workstation" width="235" />
  <img src="docs/media/phone-shell.png" alt="Checking disk space from the workstation shell" width="235" />
  <img src="docs/media/phone-showcase.png" alt="Dark Crusader in Showcase mode on the phone" width="235" />
</p>

The screenshots show a 360 dp Android phone emulator paired with a disposable demo host.

## Install Android

Open **Assets** on the beta release and download `bastion-android.apk` to your phone. Check the file against `SHA256SUMS.txt`, then open the APK. Android may ask you to allow installation from your browser or file manager. Bastion supports Android 9 and later on arm64 and x86_64. [Bastion releases](https://github.com/djcapps/Bastion/releases)

The public beta.1 release contains desktop agents only. Until the next release is published, use the signed APK supplied with the local beta or build the app below.

**Already testing beta.1?** The new application ID is `io.github.djcapps.bastion`. Install it alongside the old app. Open the new Bastion, tap **Pair workstation**, and scan a fresh code from each host. Each install has its own device identity and tabs. Keep the original install available until you have verified the new pairings.

## Pair a workstation

1. Download the host agent for your OS and CPU. Extract the archive on Linux or macOS, then run `./bastion-agent`. On Windows, launch `bastion-agent-windows-x64.exe`. [Host downloads](https://github.com/djcapps/Bastion/releases)
2. The agent opens its pairing page at `http://127.0.0.1:9845`. In Bastion, choose **Pair workstation**, then scan the QR code or paste the pairing URI. The phone needs a reachable LAN or VPN route to the agent, normally on port 9842.
3. Select the workstation to read its live telemetry. Tap **Open shell** to work there. A paired shell runs with the account that started the agent. For another machine, run `ssh user@host` in that shell to use the workstation’s installed OpenSSH client, prompts and known hosts.

The **Local console** runs a restricted interpreter on Android. Type `help` for the available diagnostics, including DNS, TCP reachability and Wake-on-LAN.

## Working from the deck

- Read storage, CPU, memory and individual GPUs. Available sensors depend on the host and driver. Pairing inventory remains visible offline.
- Open an installed shell or detected CLI tool. With a compatible agent, **Resume session** returns to the running process after a transport disconnect. Agent restarts and session expiry end that continuity.
- Use **Compact** for a small mark, **Showcase** for Dark Crusader, or **Off** for the space. Settings include Braille, Hybrid Shaded ASCII, motion controls and local text art import.

## Build

The Android client uses Kotlin, Jetpack Compose and the Rust JNI library. The host agent runs a POSIX PTY or Windows ConPTY. Pairing pins the host certificate and authenticates the phone using an Ed25519 identity. The Android Keystore protects the saved pairing data.

```sh
cargo test --workspace
cargo build --locked -p bastion-agent --release
```

For Android, install JDK 21, Android SDK 36, Build Tools 35.0.0, NDK 27.2.12479018, Rust with the `aarch64-linux-android` and `x86_64-linux-android` targets, and `cargo-ndk`. In PowerShell run:

```powershell
.\scripts\build-android.ps1
.\scripts\build-android.ps1 -Release
```

The first command produces a debug APK. The second uses the existing `android/keystore.properties` signing configuration and produces the signed APK and AAB under `android/app/build/outputs/`. CI uses `BASTION_KEYSTORE_BASE64`, `BASTION_STORE_PASSWORD`, `BASTION_KEY_ALIAS` and `BASTION_KEY_PASSWORD` repository secrets to build a draft release with the platform agents and checksums.

The [architecture notes](SPEC.md) describe the components. Original character sources and the offline conversion tools live under `characters/` and `studio/`. [Privacy policy](play-store/PRIVACY_POLICY.md) · [MIT license](LICENSE)
