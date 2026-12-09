# Bastion

Bastion lets you check disk space, watch GPU usage, and open a shell on your workstation from an Android phone. Run the agent on each Windows, Linux, or macOS machine you want to reach. Connections work over your home network or Tailscale.

**[Download Bastion v1.0.0](https://github.com/djcapps/Bastion/releases/tag/v1.0.0)** · [Choose a download for your device](https://djcapps.github.io/Bastion/)

## Pair your first workstation

1. **On your phone**, install [the Android APK](https://github.com/djcapps/Bastion/releases/download/v1.0.0/bastion-android.apk). It supports Android 9 or later on arm64 and x86_64. If Android asks, allow your browser or file manager to install the APK.
2. **On the workstation**, [download the agent](https://djcapps.github.io/Bastion/). On Windows, run the `.exe`. On Linux or macOS, extract the archive and run `./bastion-agent`. A pairing page opens on the workstation. Leave the agent running, or choose **Install & Start on Boot** to start it at login.
3. **In Bastion**, tap **Pair workstation**, then **Scan QR code**. Scan the code on the workstation. Its name appears in the app. Tap **Open shell** to start a terminal.

On a trusted LAN, connect directly. For remote access, join the same Tailscale network on both devices before pairing. [Get Tailscale](https://tailscale.com/download) · [See the setup screen](docs/media/workstation-setup.webp)

## What you can do

<img src="docs/media/workstation-readings.webp" alt="Bastion on a Galaxy Z Fold showing free disk space, a shell button, and live readings from two GPUs on a Windows workstation" width="470">

- Check CPU, memory, disk space, and GPU readings. Available sensors depend on the workstation and its drivers.
- Switch between paired machines. The host list keeps the last reported operating system when a machine goes offline. Tap its ASCII logo to see the distro, processor, and installed memory. [Browse all 38 Linux logos](docs/media/distro-ascii.webp)
- Run an installed shell as the user who started the agent. If the connection drops, tap **Resume session** to return to the same process while the agent still has it.
- Use the phone's **Local console** for DNS lookups, TCP checks, and Wake-on-LAN. Type `help` for the command list.

## Pairing and updates

The QR code is single use and expires after an hour. It gives the phone the agent's TLS certificate fingerprint. Once paired, the phone authenticates with its own key. You can revoke a phone from the workstation's pairing page.

Install Android updates over the existing app to keep your paired machines. Clearing the app's storage or uninstalling it requires pairing again. If Android installs v1 alongside a much older copy, pair each workstation in v1 before removing the old app.

On the workstation, replace the agent binary and keep `~/.bastion` (or the directory set by `BASTION_DATA_DIR`). It contains the host identity and authorized phones.

## Troubleshooting

| If this happens | What to do |
| --- | --- |
| The browser didn't open on the workstation | Open the **Pairing UI** address printed in the agent's terminal. The default is `http://127.0.0.1:9845` on that workstation. |
| You can't scan the code | Choose **Copy URI** on the workstation, paste the link into Bastion, and tap **Pair host**. Choose **New QR** if the code was used or expired. |
| A paired machine shows as offline | Check that the agent is running and the phone can reach it on TCP port `9842`. If you added Tailscale after pairing, generate a new QR with the workstation's Tailscale address and scan it. |

## Build from source

Bastion uses Kotlin and Jetpack Compose on Android and Rust for the agent and terminal. Shells run through ConPTY on Windows and a PTY on Linux and macOS.

```sh
cargo test --locked --workspace
cargo build --locked --release -p bastion-agent
```

To build the Android app on Windows, install JDK 21, Android SDK 36, Build Tools 35.0.0, NDK 27.2.12479018, and `cargo-ndk`. Add the Rust targets and build the APK in PowerShell.

```powershell
rustup target add aarch64-linux-android x86_64-linux-android
.\scripts\build-android.ps1
```

For a signed APK and App Bundle, configure `android/keystore.properties` and run `.\scripts\build-android.ps1 -Release`. [Architecture and build notes](SPEC.md) · [Privacy](https://djcapps.github.io/Bastion/privacy.html) · [MIT license](LICENSE)
