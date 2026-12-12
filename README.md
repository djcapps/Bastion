# ![Bastion](docs/media/bastion-banner.svg)

I use Bastion on my Galaxy Z Fold to check disk space, see what my GPUs are doing, and open a shell on my machines. Install the Android app on your phone and run the agent on the Windows, Linux, or macOS hosts you want to reach. You can connect over your LAN or Tailscale.

**[Download Bastion v1.0.0](https://github.com/djcapps/Bastion/releases/tag/v1.0.0)** · [Choose a download for your device](https://djcapps.github.io/Bastion/) · [Pair your first workstation](#pair-your-first-workstation)

**Current source on main** · Android 1.1.3 (build 10) and workstation agent 1.1.1. The download above is the published 1.0.0 release. See [Build from source](#build-from-source) for the current code.

In the terminal, press **Ctrl+T** to open another shell of the same type on the same workstation. **Ctrl+Shift+T** takes you to the Deck to choose a different shell or host. The original tab and its draft stay open. [Terminal controls](docs/terminal-tools.md) · [Session recovery and memory](docs/terminal-memory.md)

## Bastion in action

<a href="https://djcapps.github.io/Bastion/examples.html">
  <picture>
    <source media="(prefers-reduced-motion: reduce)" srcset="https://djcapps.github.io/Bastion/media/windows-workstation.webp">
    <img src="docs/media/bastion-in-action.gif" alt="Windows and Fedora on the Fold, followed by a PowerShell hardware check and a local Qwen session." width="720">
  </picture>
</a>

[Full-size screenshots and video player](https://djcapps.github.io/Bastion/examples.html)

### Check a Proxmox cluster from one paired host

Cloyster is my three-node Proxmox cluster. I run the agent on my headless P920, which sits outside the cluster. On my Fold I tap **View guests** to see each VM or LXC container, its ID, whether it's running, and which node it's on. When a guest migrates, it shows up under the new node on the next refresh.

<a href="https://djcapps.github.io/Bastion/examples.html#proxmox"><img src="docs/media/proxmox-live.webp" alt="Cloyster on the Fold: 3 nodes, 8 VMs and 6 containers. View guests opens the inventory." width="680"></a>

<details>
<summary>See the expanded guest list with example hosts</summary>

<a href="docs/media/proxmox-inventory.webp"><img src="docs/media/proxmox-inventory.webp" alt="Three sample nodes with running VMs and LXC containers, guest IDs and a stopped Debian VM template" width="470"></a>

</details>

For this setup I'm running the **1.1 source build** on both the Fold and the P920. The read-only Proxmox token stays on the P920. [See the guest list](https://djcapps.github.io/Bastion/examples.html#proxmox) · [Set up a headless server](docs/proxmox.md)

### Windows and Fedora

My Windows 11 desktop has an RTX 5090 and an RTX 4090. I can check each card's VRAM and temperature before opening PowerShell. On my Fedora 44 laptop the same screen shows the RTX 4090 Laptop GPU and free space on `/`. The shell I use there is Bash.

<a href="docs/media/windows-workstation.webp"><img src="docs/media/windows-workstation.webp" alt="Windows 11 desktop connected in Bastion" width="340"></a>
<a href="docs/media/fedora-workstation.webp"><img src="docs/media/fedora-workstation.webp" alt="Fedora Linux 44 laptop connected in Bastion" width="340"></a>

### Check hardware from PowerShell

I ran `.\hardware.ps1` in the desktop's PowerShell session from my Fold. The 16 cores and 32 threads in the output are from my Ryzen 9 9950X. The script also prints VRAM usage for each NVIDIA card and free space on each drive. [Get the PowerShell script](examples/hardware.ps1)

<a href="docs/media/windows-hardware-shell.webp"><img src="docs/media/windows-hardware-shell.webp" alt="Hardware report from PowerShell running on the Windows workstation through Bastion" width="520"></a>

### Run a local model

I started Qwen3.8 Flash-Next on both desktop GPUs and took this screenshot at 65%. Once it loaded, I asked “hey. hows the system doing today?” in OpenCode. Qwen reported 97% load on the 5090 and 96% on the 4090, along with temperatures and power draw for both. [Watch the 15-second recording](https://djcapps.github.io/Bastion/examples.html#qwen)

<a href="https://djcapps.github.io/Bastion/examples.html#qwen"><img src="docs/media/qwen-loading.webp" alt="Bastion's PowerShell tab showing Qwen loading on an RTX 5090 and RTX 4090, with progress at 65%" width="560"></a>

## Pair your first workstation

1. **On your phone**, install [the Android APK](https://github.com/djcapps/Bastion/releases/download/v1.0.0/bastion-android.apk). It supports Android 9 or later on arm64 and x86_64. If Android asks, allow your browser or file manager to install the APK.
2. **On the workstation**, [download the agent](https://djcapps.github.io/Bastion/). On Windows, run the `.exe`. On Linux or macOS, extract the archive and run `./bastion-agent`. A pairing page opens on the workstation. Leave the agent running, or choose **Install & Start on Boot** to start it at login.
3. **In Bastion**, tap **Pair workstation**, then **Scan QR code**. Scan the code on the workstation. Its name appears in the app. Tap **Open shell** to start a terminal.

On a trusted LAN, connect directly. For remote access, join the same Tailscale network on both devices before pairing. [Get Tailscale](https://tailscale.com/download) · [See the setup screen](docs/media/workstation-setup.webp)

Tap a host's ASCII logo to see its operating system, processor, and installed memory. If your connection drops, tap **Resume session** to get back to the shell while the agent still has it running. For DNS lookups, TCP checks, or Wake-on-LAN from the phone itself, open **Local console**. [Browse the distro logos](docs/media/distro-ascii.webp)

**Headless server?** SSH in from another computer, run `./bastion-agent serve --pair --no-browser`, and scan the QR code in your terminal. If the agent already runs as a service, run `bastion-agent pair` as its service account to print a fresh code. [Headless pairing and Proxmox setup](docs/proxmox.md)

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
