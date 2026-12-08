<div align="center">
  <img src="docs/media/banner.png" alt="Bastion banner" width="760" />

  <h1>Bastion</h1>

  <p>
    A fast Android terminal, workstation telemetry deck, and zero-config QR host agent for homelabs.<br />
    Native Kotlin + Rust core. Direct TLS 1.3 over LAN and Tailscale. No cloud relay, no accounts, no phone-side AI bloat.
  </p>

  <p>
    <a href="https://djcapps.github.io/bastion/"><img src="https://img.shields.io/badge/Download_Agent-Windows_%7C_macOS_%7C_Linux-F2F4F8?style=for-the-badge&labelColor=0B0C0E" alt="Download Agent" /></a>
    <a href="https://github.com/djcapps/bastion/releases"><img src="https://img.shields.io/github/v/release/djcapps/bastion?style=for-the-badge&label=Release&color=67C587&labelColor=0B0C0E" alt="Latest Release" /></a>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-78808C?style=for-the-badge&labelColor=0B0C0E" alt="License" /></a>
  </p>

  <p>
    <a href="https://djcapps.github.io/bastion/">Download Page</a> &middot;
    <a href="#quick-start">Quick Start</a> &middot;
    <a href="#screenshots">Screenshots</a> &middot;
    <a href="#what-goes-into-the-qr-code">QR Auto-Detection</a> &middot;
    <a href="#architecture">Architecture</a> &middot;
    <a href="https://djcapps.github.io/bastion/privacy.html">Privacy</a>
  </p>
</div>

---

<div align="center">
  <table>
    <tr>
      <td align="center" width="33%">
        <img src="docs/media/deck-oled.png" alt="Bastion OLED command deck on Galaxy Z Fold 8" width="260" /><br />
        <sub><b>OLED Command Deck</b><br />Live CPU, RAM, multi-GPU, disks, and shells</sub>
      </td>
      <td align="center" width="33%">
        <img src="docs/media/terminal-live.png" alt="Live VT100 terminal with floating completion and macro bar" width="260" /><br />
        <sub><b>120Hz Native Terminal</b><br />Remote tab-complete, macros, clipboard, history</sub>
      </td>
      <td align="center" width="33%">
        <img src="docs/media/phone-local-deck.png" alt="Local phone deck with Braille renderer" width="260" /><br />
        <sub><b>Local Mode &amp; Foldable Layout</b><br />Built-in Rust shell + Wake-on-LAN</sub>
      </td>
    </tr>
  </table>
</div>

### Live 120 FPS ASCII &amp; Braille Mascots

Rendered natively from Rust (`DKB2` 2x4 Braille and `DKH2` Hybrid Shaded Gothic ASCII) directly onto an Android OLED canvas with touch-drag rotation and zero frame drops.

<div align="center">
  <table>
    <tr>
      <td align="center">
        <img src="docs/media/dark-crusader.gif" alt="Dark Crusader spinning ASCII turntable" height="220" /><br />
        <sub><b>Dark Crusader</b></sub>
      </td>
      <td align="center">
        <img src="docs/media/eclipse-templar.gif" alt="Eclipse Templar spinning ASCII turntable" height="220" /><br />
        <sub><b>Eclipse Templar</b></sub>
      </td>
      <td align="center">
        <img src="docs/media/necro-knight.gif" alt="Necro Knight spinning ASCII turntable" height="220" /><br />
        <sub><b>Necro Knight</b></sub>
      </td>
    </tr>
  </table>
</div>

---

## Why Bastion

Most mobile SSH apps make simple homelab tasks annoying. You end up typing raw IPs on a phone keyboard, managing private keys by hand, fighting broken line wrapping on pinch-zoom, and switching profiles every time you walk off Wi-Fi onto cellular + Tailscale.

Bastion splits the job cleanly into two native Rust-backed pieces:

1. **`bastion-agent`** runs as a single ~8 MB binary on your Windows, macOS, or Linux machine. Double-click it (or run a one-liner), and it scans your hardware, GPUs, shells, local AI servers, and CLI coding harnesses, then opens a local QR code in your browser.
2. **Bastion Android** scans that one QR code, locks your host's TLS 1.3 fingerprint with a hardware-backed Android Keystore Ed25519 key, and automatically races LAN and Tailscale endpoints so leaving home Wi-Fi for 5G stays connected.

---

## Screenshots

### Desktop QR Pairing Portal (`127.0.0.1:9845`) &amp; Public Download Page

<div align="center">
  <table>
    <tr>
      <td align="center" width="50%">
        <img src="docs/media/desktop-qr-portal.png" alt="Desktop Black Glass QR pairing dashboard" width="440" /><br />
        <sub><b>Desktop Pairing Portal</b>: auto-detected hardware, GPUs, local AI, live scan status, 1-click Start on Boot</sub>
      </td>
      <td align="center" width="50%">
        <img src="docs/media/download-page.png" alt="Bastion GitHub Pages download site" width="440" /><br />
        <sub><b>Web Download Page</b>: auto-detects Windows / macOS / Linux with 1-click download and copyable installers</sub>
      </td>
    </tr>
  </table>
</div>

---

## Quick Start

### 1. Link your desktop or homelab server (15 seconds)

Open **[djcapps.github.io/bastion](https://djcapps.github.io/bastion/)** on the machine you want to control and download the single binary for your OS, or run the one-line installer:

**Windows (PowerShell)**
```powershell
irm https://djcapps.github.io/bastion/install.ps1 | iex
```

**macOS &amp; Linux**
```sh
curl -fsSL https://djcapps.github.io/bastion/install.sh | sh
```

Or just download `bastion-agent-windows-x64.exe` from [Releases](https://github.com/djcapps/bastion/releases) and double-click it. It starts on port `9842` and opens your local pairing page at `http://127.0.0.1:9845`.

### 2. Scan from Bastion Android

1. Open **Bastion** on Android.
2. Tap **`+ Add host`** -> **`Scan QR code`**.
3. Point your camera at the QR code on your desktop screen.
4. Click **`Install & Start on Boot`** in the desktop dashboard so the agent runs quietly on every login.

Need to hit a plain Linux box, router, or NAS without installing an agent? Switch to the **`Standard SSH`** tab in `+ Add host` for built-in `russh` password/key fallback.

---

## What Goes Into the QR Code

When `bastion-agent` starts, it runs a fast (< 250 ms) local scan and packs the host's identity, network routes, hardware, and local AI capabilities into a compact `bastion://pair?...` URI (under 420 bytes so phone cameras lock on immediately):

| Field | Key | What `bastion-agent` Auto-Detects |
| :--- | :--- | :--- |
| **Pinned Identity** | `fp`, `tok` | Self-signed TLS 1.3 cert SHA-256 fingerprint + 60-minute one-time pairing token |
| **Dual Network** | `lan`, `ts`, `port` | Local LAN IPv4 + Tailscale `100.x` IP (raced in parallel by the phone) |
| **Wake-on-LAN** | `mac` | Physical NIC MAC addresses for 1-tap WOL from the Deck |
| **Hardware** | `cpu`, `ram`, `gpu` | CPU model &amp; threads, total RAM, NVIDIA GPUs (`nvidia-smi`) + Windows/macOS AMD/Intel/Apple GPU fallback |
| **Shells** | `sh` | PowerShell 7 (`pwsh`), Windows PowerShell, CMD, WSL2, Zsh, Bash |
| **Local AI &amp; Harnesses** | `ai` | CLI agents (`Codex`, `Claude`, `OpenCode`, `Hermes`, `Antigravity`, `Gemini`, `Aider`, `Goose`) + live local HTTP servers (`Ollama :11434`, `LM Studio :1234`, `vLLM :8000`, `llama.cpp :8080`, `ComfyUI :8188`, `Open WebUI :3000`) |
| **Runtimes** | `rt` | `docker`, `podman`, `kubectl`, `proxmox`, `tailscale`, local NUT `ups` |

Bastion Android stores this snapshot right on the paired host card, so even when a workstation is asleep you can see its hardware, GPUs, and installed AI tools right above the `Wake` button.

---

## Features

- **Pure `#000000` Black Glass UI**: built for OLED cover screens and unfolded foldables (side-by-side 46/54 split on Z Fold inner screens, stacked on phones).
- **Native 120Hz Rust VT100 Terminal**: full xterm-256 and truecolor parser (`vte`) rendered directly to Android Canvas with debounced pinch-to-zoom PTY resizing and raw IME input (no predictive text bugs or swallowed characters).
- **3-Layer Mobile Completion Bar**: live remote shell completion (`TabExpansion2` on PowerShell, paths on CMD/bash), 1-tap editable macros, recent command history, clipboard `COPY`/`PASTE`, extra keys (`ESC`, `TAB`, `CTRL`, `ALT`, `^C`, arrows), and a compact CLI prompt composer (`y` / `n` / `Send`).
- **Live Telemetry &amp; Local AI Passthrough**: real-time CPU, RAM, multi-GPU utilization/thermals/VRAM/watts, disks, NUT UPS status, 1-tap CLI harness launch, and direct streaming to host Ollama/OpenAI-compatible endpoints without running any AI models on the phone.
- **Play-Store-Safe Local Shell**: built-in Rust local shell (`ssh`, `wake`, `ping`, `http`, `lab`, pipes) works completely offline.

---

## Architecture

```mermaid
flowchart LR
    subgraph Phone["Bastion Android (Kotlin + Jetpack Compose)"]
        UI["Black Glass Deck & 120Hz Canvas"]
        Term["VT100 Terminal + 3-Layer Bar"]
        Core["libbastion_core.so (Rust JNI: arm64-v8a + x86_64)"]
        UI --> Core
        Term --> Core
    end

    subgraph Desktop["Host Machine (Windows / macOS / Linux)"]
        Portal["Loopback QR Portal (127.0.0.1:9845)"]
        Agent["bastion-agent (wss://0.0.0.0:9842 + mDNS)"]
        Detect["Hardware / GPU / Shells / Local AI Scanner"]
        PTY["ConPTY / POSIX PTY + TabExpansion2"]
        Portal --> Agent
        Agent --> Detect
        Agent --> PTY
    end

    subgraph Fallback["Stock Servers / Routers"]
        SSH["Standard OpenSSH (Port 22)"]
    end

    Core <-->|"Pinned TLS 1.3 + Ed25519 (LAN / Tailscale race)"| Agent
    Core <-->|"russh Fallback"| SSH
```

### Repository Layout

| Path | Description |
| :--- | :--- |
| `crates/bastion-proto/` | Shared wire protocol, v2 QR URI codec, telemetry and harness schemas |
| `crates/bastion-core/` | Rust JNI core (`libbastion_core.so`): VT100 engine, TLS/Ed25519 client, `russh`, WOL, local shell, `DKB2`/`DKH2` renderer |
| `crates/bastion-agent/` | Single-binary desktop agent: ConPTY/PTY, hardware + local AI detector, loopback QR portal, Windows/macOS/Linux service installer |
| `android/` | Native Kotlin + Jetpack Compose Android app (Hardware Keystore crypto, CameraX/MLKit QR scanner, R8 release signing) |
| `docs/` | GitHub Pages download site (`index.html`), HTTPS privacy policy (`privacy.html`), 1-line installers (`install.ps1`, `install.sh`), and media |
| `studio/` | Optional self-hosted Character Studio baker (`DKB2`/`DKH2`) + `import_ascii.py` CLI for custom ASCII art |
| `scripts/` | Build and local installer helper scripts |

---

## Security

- **No cloud relay and no accounts**: traffic travels strictly between your phone and your machines over LAN or your own VPN (Tailscale / WireGuard).
- **Certificate pinning + Ed25519**: the QR code pins the host's TLS 1.3 certificate SHA-256 fingerprint. Your phone generates its own Ed25519 keypair sealed inside hardware-backed Android Keystore (AES-256-GCM) and excluded from Android cloud backups (`allowBackup="false"`).
- **Loopback-only desktop dashboard**: `http://127.0.0.1:9845` refuses non-local binds and requires a per-session CSRF token on every `POST` action (`regen-qr`, `install-service`, `revoke`).
- **One-time pairing tokens**: tokens expire after 60 minutes, and you can revoke any phone in one click from the desktop portal or `bastion-agent status`.

---

## Building From Source

### Host Agent (Windows, macOS, Linux)

```bash
cargo test --workspace
cargo build -p bastion-agent --release
```

Run `./target/release/bastion-agent` (or double-click `bastion-agent.exe` on Windows) to start the service and open the QR pairing portal.

### Android App (Debug &amp; Signed Release AAB)

Requires Rust (`aarch64-linux-android` + `x86_64-linux-android`), `cargo-ndk`, JDK 21, and Android SDK 35 + NDK 27:

```powershell
# Fast debug APK (arm64-v8a + x86_64)
.\scripts\build-android.ps1

# Signed Play Store AAB + Release APK (requires android/keystore.properties)
.\scripts\build-android.ps1 -Release
```

### Importing Custom ASCII / Braille Art

Drop any `.txt`, `.ans`, or folder of rotation frames into `studio/import_ascii.py` to compile straight into Bastion's native atlas format:

```powershell
python studio/import_ascii.py --id my_knight --name "My Knight" --input characters/custom/ --magic umbral_violet --sync-android
```

---

## License

MIT License. See [LICENSE](LICENSE).
