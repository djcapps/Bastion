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

1. **Connect your phone and computer.** On the same trusted home or office network, you can pair directly. For access away from that network, one option is to install Tailscale on both devices and connect them to the same Tailscale network before pairing. [Get Tailscale](https://tailscale.com/download)
2. **Run the agent on the computer you want to control.** Open **Assets** on the GitHub release. On Windows x64, launch `bastion-agent-windows-x64.exe`. On Linux or macOS, download the archive for your CPU, extract it, and run `./bastion-agent` in the extracted folder. Leave the agent running. [Host downloads](https://github.com/djcapps/Bastion/releases)
3. **Scan the computer’s QR code with your phone.** The agent opens a pairing page in the computer’s browser and prints a QR code in its terminal. In Bastion, choose **Pair workstation** and tap **Scan QR code**. You can also choose **Copy URI** on the computer, paste it into Bastion, and tap **Pair host**.

If the browser does not open, use the **Pairing UI** address printed in the computer’s terminal (usually `http://127.0.0.1:9845`). If you add Tailscale later, check that the page shows the computer’s **Tailscale IP**, choose **New QR**, and pair again. The phone needs to reach the computer on TCP port 9842 by default.

Select the paired workstation to read live telemetry, then tap **Open shell** to work there. The shell runs with the account that started the agent. Repeat the setup on each computer you want to pair, or run `ssh user@host` in the shell to use the workstation’s installed OpenSSH client.

The **Local console** runs a restricted interpreter on Android. Type `help` for the available diagnostics, including DNS, TCP reachability and Wake-on-LAN.

## Working from the deck

- The workstation header shows its operating system and a compact ASCII logo. The host agent reads the Linux distribution from `os-release`, so Fedora and Arch get distinct marks. The phone remembers the last reported OS for each workstation.
- Tap the logo for a detailed ASCII rendering beside the host’s OS, processor and installed memory. The catalog includes 38 Linux distributions. [Distro gallery](docs/media/distro-ascii.webp) · [Fedora on Android](docs/media/fedora-ascii.webp)
- Read storage, CPU, memory and individual GPUs. Available sensors depend on the host and driver. Pairing inventory remains visible offline.
- Open an installed shell or detected CLI tool. With a compatible agent, **Resume session** returns to the running process after a transport disconnect. Agent restarts and session expiry end that continuity.
- Use **Compact** for a small mark, **Showcase** for Dark Crusader, or **Off** for the space. Settings include Braille, Hybrid Shaded ASCII, motion controls and local text art import.

<img src="docs/media/host-os.png" alt="Android workstation headers showing the Windows, Fedora and Arch Linux ASCII logos" width="380" />

These Android captures show a Windows 11 Pro host, Fedora running under WSL, and a test agent with Arch Linux release metadata.

### Keep paired workstations

Install new APKs over the existing Bastion app. The phone keeps its identity and encrypted pairing list through app updates, restarts and offline use. An encrypted local recovery copy protects against a damaged roster. Removing a workstation also updates the recovery copy. Android’s **Clear storage** and uninstall actions erase the phone’s pairing data.

When updating the desktop agent, keep its data directory. It contains the certificate pinned by the phone and the list of authorized devices. The updated agent preserves these files and reports a storage problem if it cannot read them.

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
