# ![Bastion](docs/media/bastion-banner.svg)

Bastion lets you check disk space, watch GPU usage, and open a shell on your workstation from an Android phone. Run the agent on each Windows, Linux, or macOS machine you want to reach. Connections work over your home network or Tailscale.

**[Download Bastion v1.0.0](https://github.com/djcapps/Bastion/releases/tag/v1.0.0)** · [Choose a download for your device](https://djcapps.github.io/Bastion/) · [Pair your first workstation](#pair-your-first-workstation)

## Bastion in action

<a href="https://djcapps.github.io/Bastion/examples.html">
  <picture>
    <source media="(prefers-reduced-motion: reduce)" srcset="https://djcapps.github.io/Bastion/media/windows-workstation.webp">
    <img src="docs/media/bastion-in-action.gif" alt="Bastion switches from a Windows desktop to a Fedora laptop, runs a hardware check in PowerShell, then shows a local Qwen session." width="720">
  </picture>
</a>

[Full-size screenshots and video player](https://djcapps.github.io/Bastion/examples.html)

### Check a Proxmox cluster from one paired host

One headless P920 gives this Fold a view of the whole Cloyster cluster. The card below is a live capture from the phone. Tap **View guests** to see which node owns each VM or LXC container, whether it's running, and its VMID. If a guest migrates, it moves to its new node on the next refresh.

<a href="https://djcapps.github.io/Bastion/examples.html#proxmox"><img src="docs/media/proxmox-live.webp" alt="Cloyster on the Fold: 3 nodes, 8 VMs and 6 containers. View guests opens the inventory." width="680"></a>

<details>
<summary>See the expanded guest list with example hosts</summary>

<a href="docs/media/proxmox-inventory.webp"><img src="docs/media/proxmox-inventory.webp" alt="Three sample nodes with running VMs and LXC containers, guest IDs and a stopped Debian VM template" width="470"></a>

</details>

The 1.1 source build adds this view to the Android app and host agent. The agent keeps the read-only Proxmox token on the paired server. [See the guest list](https://djcapps.github.io/Bastion/examples.html#proxmox) · [Set up a headless server](docs/proxmox.md)

### Windows and Fedora

The same Galaxy Z Fold is connected to both machines. On the Windows 11 desktop, you can check VRAM and temperature for the RTX 5090 and RTX 4090, then open PowerShell. On the Fedora Linux 44 laptop, you can check free space on `/`, see the RTX 4090 Laptop GPU, and open Bash.

<a href="docs/media/windows-workstation.webp"><img src="docs/media/windows-workstation.webp" alt="Windows 11 desktop connected in Bastion" width="340"></a>
<a href="docs/media/fedora-workstation.webp"><img src="docs/media/fedora-workstation.webp" alt="Fedora Linux 44 laptop connected in Bastion" width="340"></a>

### Check hardware from PowerShell

In a Windows shell opened from the Fold, `.\hardware.ps1` reports the Ryzen 9 9950X's 16 cores and 32 threads, how much VRAM each NVIDIA card is using, and the free space on each drive. [Get the PowerShell script](examples/hardware.ps1)

<a href="docs/media/windows-hardware-shell.webp"><img src="docs/media/windows-hardware-shell.webp" alt="Hardware report from PowerShell running on the Windows workstation through Bastion" width="520"></a>

### Run a local model

This screenshot from the Fold catches Qwen3.8 Flash-Next at 65%, loading on the RTX 5090 and RTX 4090. The recording follows the session into OpenCode. Asked how the system is doing, Qwen reports 97% load on the 5090 and 96% on the 4090, with temperatures and power draw for both. [Watch the 15-second recording](https://djcapps.github.io/Bastion/examples.html#qwen)

<a href="https://djcapps.github.io/Bastion/examples.html#qwen"><img src="docs/media/qwen-loading.webp" alt="Bastion's PowerShell tab showing Qwen loading on an RTX 5090 and RTX 4090, with progress at 65%" width="560"></a>

## Pair your first workstation

1. **On your phone**, install [the Android APK](https://github.com/djcapps/Bastion/releases/download/v1.0.0/bastion-android.apk). It supports Android 9 or later on arm64 and x86_64. If Android asks, allow your browser or file manager to install the APK.
2. **On the workstation**, [download the agent](https://djcapps.github.io/Bastion/). On Windows, run the `.exe`. On Linux or macOS, extract the archive and run `./bastion-agent`. A pairing page opens on the workstation. Leave the agent running, or choose **Install & Start on Boot** to start it at login.
3. **In Bastion**, tap **Pair workstation**, then **Scan QR code**. Scan the code on the workstation. Its name appears in the app. Tap **Open shell** to start a terminal.

On a trusted LAN, connect directly. For remote access, join the same Tailscale network on both devices before pairing. [Get Tailscale](https://tailscale.com/download) · [See the setup screen](docs/media/workstation-setup.webp)

After pairing, tap the host's ASCII logo for its operating system, processor, and installed memory. A disconnected shell can be resumed while the agent still has the process. The phone's **Local console** includes DNS lookup, TCP checks, and Wake-on-LAN. [Browse the distro logos](docs/media/distro-ascii.webp)

**Headless server?** In an SSH session from another computer, run `./bastion-agent serve --pair --no-browser` and scan the QR code printed in that terminal. On a server already running the agent, use `bastion-agent pair` as the service account to print a fresh code. With the 1.1 agent and Android app, one paired machine can also show the VMs and containers across a Proxmox cluster. [Set up a cluster view](docs/proxmox.md)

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
