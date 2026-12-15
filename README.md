# ![Bastion](docs/media/bastion-banner.svg)

I built Bastion for the times I want to check on a machine without going back to my desk. On my Fold I can see how much VRAM is free, pick up a shell I left running or open the desktop if I need the GUI.

**[Download the Android APK](https://github.com/djcapps/Bastion/releases/download/v1.2.0/bastion-android.apk)** · [Get the agent for your computer](https://djcapps.github.io/Bastion/#download) · [All 1.2.0 files and checksums](https://github.com/djcapps/Bastion/releases/tag/v1.2.0)

Start the agent on your computer and scan its QR code once. The next time you open Bastion it checks your saved computers. If a machine is asleep, you can still see what’s in it. [Pair your first workstation](#pair-your-first-workstation)

## A look at 1.2

<a href="docs/media/120-deck.png"><img src="docs/media/120-deck.png" width="31%" alt="A connected workstation with desktop and shell controls and live GPU, memory and storage readings"></a>
<a href="docs/media/120-setup.png"><img src="docs/media/120-setup.png" width="31%" alt="Connecting a computer by QR code, image or link"></a>
<a href="docs/media/120-console.png"><img src="docs/media/120-console.png" width="31%" alt="Local console showing built-in diagnostics and cursor controls"></a>

[Watch the recordings](https://djcapps.github.io/Bastion/examples.html#recordings) · [Pairing options](https://djcapps.github.io/Bastion/media/120-overview.mp4) · [Stop and restart the agent](https://djcapps.github.io/Bastion/media/120-reconnect.mp4) · [Phone console and history](https://djcapps.github.io/Bastion/media/120-console.mp4)

The middle clip shows what happens when the agent goes away. The live numbers disappear, the hardware list stays put, and the readings come back on their own. I used a test workstation for the recordings. Bastion blocks screen capture while a remote desktop or its sign-in window is open.

### Remote desktop

Tap **Desktop** on the Deck or **RDP** in a terminal. Tap directly on the screen or use it as a trackpad. Pinch to zoom, scroll with two fingers, or use a mouse and keyboard. Minimize the desktop to get back to your shell. The computer needs an RDP server and a separate sign-in. [Setup, certificate checks and gestures](docs/rdp.md)

### Terminal

**Ctrl+T** opens another shell on the same workstation. **Ctrl+Shift+T** takes you back to the Deck. The original tab and its draft stay open. [Terminal controls](docs/terminal-tools.md) · [Session recovery](docs/terminal-memory.md)

## My homelab

### Check a Proxmox cluster from one paired host

Cloyster is my three-node Proxmox cluster. I run the agent on my headless P920, which sits outside the cluster. On my Fold I tap **View guests** to see each VM or LXC container, its ID, whether it's running, and which node it's on. When a guest migrates, it shows up under the new node on the next refresh.

<a href="https://djcapps.github.io/Bastion/examples.html#proxmox"><img src="docs/media/proxmox-live.webp" alt="Cloyster on the Fold: 3 nodes, 8 VMs and 6 containers. View guests opens the inventory." width="680"></a>

<details>
<summary>See the expanded guest list with example hosts</summary>

<a href="docs/media/proxmox-inventory.webp"><img src="docs/media/proxmox-inventory.webp" alt="Three sample nodes with running VMs and LXC containers, guest IDs and a stopped Debian VM template" width="470"></a>

</details>

These earlier screenshots show the 1.1 build on the Fold and P920. The read-only Proxmox token stays on the P920. [See the guest list](https://djcapps.github.io/Bastion/examples.html#proxmox) · [Set up a headless server](docs/proxmox.md)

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

[Grab the agent for Windows, Linux or macOS](https://djcapps.github.io/Bastion/#download) and install the Android app on your phone.

1. **Run the agent on the computer.** Open the Windows executable or extract the Linux or macOS archive and run `./bastion-agent`. Use the account whose shells you want to open. The first launch opens a private pairing page. Choose **New code** if you need one. Leave the process running or choose **Run at login**.
2. **Connect both devices.** Use a trusted LAN or a private VPN such as [Tailscale](https://tailscale.com/download). The agent uses TCP 9842 by default. Keep the dashboard and desktop ports private.
3. **Open Bastion on Android 9 or later.** Tap **Scan QR code**. You can also paste a link from **Copy link** or choose a QR image. Only pair with a computer you trust. A paired phone can run commands as the agent's user.
4. **Choose Shell or Desktop.** Shell opens the first available shell. Use a chip for a particular shell. **Desktop** connects to an existing RDP service. [Check the listener and sign in](docs/rdp.md). You can minimize it, work in a terminal, then restore the same window.

With more than one computer, **Switch host** shows the selected machine, current connection and address. Machines with the same name also have short identifiers. Choose **Deck options → Edit workstation** for a local name such as `Studio` or `Lab`. Tapping the ASCII logo shows more detail. The local console works without pairing.

**Headless server?** Run `./bastion-agent serve --pair --no-browser` in an SSH session, or use `bastion-agent pair` as the running agent's user. Keep the one-time QR and link private. [Headless pairing and Proxmox setup](docs/proxmox.md)

## Pairing and updates

A 1.2.0 QR authorizes one phone within ten minutes. The phone pins the agent's certificate and uses its own key on later connections. After pairing the QR can expire. Bastion keeps the workstation and last known hardware in encrypted phone storage. It automatically checks saved routes when you return to the app or change networks. If a pairing reply is interrupted, reopen Bastion to check the original key before requesting another code.

Install updates over the same Android app from the same signing channel. Keep the agent's data directory (normally `~/.bastion`, configurable through `BASTION_DATA_DIR`) when replacing its executable. The Android test build has a separate app ID and its own pairings. Clearing app storage, uninstalling, losing the host's identity, or revoking this phone can require another scan. **Remove workstation** removes the local profile. **Revoke** on the computer ends the agent's authorization.

**Resume** reopens the current tab and reconnects to the original shell while the agent still has that session. A reboot ends the shell. The pairing remains. RDP uses a separate account and certificate. Saving its password with Android device authentication is optional.

## Troubleshooting

| Symptom | Next step |
| --- | --- |
| The pairing page closed | Open Bastion Agent again. If needed, open the URL in the private `portal-9842.txt` file inside the agent data directory. The filename uses the agent port. Keep that link on the computer. |
| Camera permission is off | Choose **Use a link or QR image**. Use **Copy link** on the computer or select a QR image privately on your phone. For another phone, choose **Pair another phone**. |
| A computer is offline | Check the agent, Wi-Fi or VPN. For a Tailscale-only computer, tap **Open Tailscale**, connect and return to Bastion. Being on the same Wi-Fi can still leave a private route unavailable. If an address changed, use **Check address**. Bastion verifies the original identity before saving it. Use **Wake** if the computer supports Wake-on-LAN and is on your local network. |
| RDP is unavailable | Confirm Remote Desktop is configured on the host and check the port in **Options**. Stop on a certificate change and [verify the listener](docs/rdp.md#verify-the-listener). |
| A phone was lost | Revoke it from the computer. Review any separately signed-in desktop sessions on the host. |

## Build from source

Bastion uses Kotlin and Jetpack Compose on Android and Rust for the agent and terminal. Shells run through ConPTY on Windows and a PTY on Linux and macOS.

```sh
cargo test --locked --workspace
cargo build --locked --release -p bastion-agent
```

Run `bastion-agent --notices` for the licenses bundled in the executable. The Android app includes [font](android/app/src/main/assets/font-notices), [Rust](android/app/src/main/assets/native-notices), [FreeRDP and OpenSSL](android/app/src/main/assets/rdp-notices) and [ZXing](android/app/src/main/assets/zxing-notices) notices.

To build the Android app on Windows, install JDK 21, Android SDK 36, Build Tools 35.0.0, NDK 27.2.12479018, and `cargo-ndk`. First [build the RDP libraries](docs/rdp.md#build-locally) in Linux or WSL with the matching Linux NDK. Then add the Rust targets and build the APK in PowerShell.

```powershell
rustup target add aarch64-linux-android x86_64-linux-android
.\scripts\build-android.ps1
```

For a signed APK and App Bundle, configure `android/keystore.properties` and run `.\scripts\build-android.ps1 -Release`. [Play review checklist](play-store/PLAY_REVIEW.md) · [Architecture and build notes](SPEC.md) · [Privacy](https://djcapps.github.io/Bastion/privacy.html) · [MIT license](LICENSE)
