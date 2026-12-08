# Bastion — Architecture & Build Blueprint

A thin, fast, Android-first mobile command deck and terminal for homelabs and workstations — built with **Native Kotlin (Jetpack Compose)** + a **shared Rust core**, zero on-device AI bloat, zero-config QR host pairing, native 60–120 FPS Braille/Hybrid ASCII mascots, and an isolated self-hosted Character Studio pipeline.

---

## 1. Agreed Product Decisions

| Area | Decision |
| :--- | :--- |
| **Codename / Brand** | **Bastion** (`bastion-android`, `bastion-core`, `bastion-agent`, `bastion-studio`) |
| **Distribution** | Public Google Play Store, **Android-only first** (friends beta first; monetize Character Studio credits once battle-tested) |
| **Tech Stack** | Native **Kotlin + Jetpack Compose** (Android) + **shared Rust core** (via UniFFI) + single-binary **Rust Host Agent** (Windows/Linux/macOS) |
| **Host Connection** | **Hybrid:** 1-command `bastion-agent` (QR Ed25519 pairing, native ConPTY/POSIX PTY, live telemetry) **+ plain standard SSH fallback** for stock servers/routers |
| **Networking** | LAN auto-discovery (`mDNS`) + automatic **Tailscale / WireGuard / ZeroTier** failover (zero cloud relay in v1) |
| **Local Phone Mode** | **Play-Store-safe built-in Rust local shell** (`ssh`, `sftp`, `wake`, `ping`, `http`, `jq`, telemetry, pipes, script macros) + optional Termux bridge |
| **Terminal & Completion** | Multi-shell (**PowerShell, pwsh, CMD, WSL2, bash, zsh**) + **3-Layer Floating Completion Bar** (live remote `TabExpansion2`/bash/CMD completion + fuzzy history & parameterized macros + compact terminal key strip) |
| **Host AI / Harnesses** | **Zero phone AI.** Thin, utilitarian detection (`Harnesses: OpenCode · Hermes · Codex · Claude · Ollama`) with 1-tap terminal launch, clean multi-line prompt bar (`y`/`n`/`Esc`), and thin streaming for host HTTP endpoints |
| **Characters & Studio** | Curated built-in Knight roster rendered natively at 60–120 FPS in **Braille 2×4 (`DKB2`)** & **Hybrid Shaded ASCII (`DKH2`)** + isolated **Mini-Rack VM (`bastion-studio`)** running our exact Dark Crusader baker with pluggable Stage-1 (`DJ-WKS2` RTX 5090/4090 worker when online, external 3D/image API fallback when asleep) |
| **Home-Screen Widgets** | Deferred to **v1.1** (native Jetpack Glance Black Glass AppWidgets) so v1 ships fast and clean |

---

## 2. System Architecture

```mermaid
flowchart LR
    subgraph Phone["Bastion Android App (Kotlin + Jetpack Compose)"]
        UI["Obsidian Glass UI & 120Hz Canvas (DKB2 / DKH2)"]
        TermUI["Terminal View + 3-Layer Tab-Complete Bar"]
        Core["bastion-core (Rust via UniFFI): VT100, SSH, WOL, Local Shell, DKB2/DKH2 Engine"]
        UI --> Core
        TermUI --> Core
    end

    subgraph Hosts["Paired Workstations & Homelab Nodes"]
        Agent["bastion-agent (Rust binary): QR Pairing, ConPTY/PTY, TabExpansion2/compgen, NVML/UPS Telemetry, Harness Detector"]
        SSH["Any Standard SSH Server (Fallback)"]
        Harnesses["Host CLI & AI: PowerShell, CMD, WSL, Bash, Codex, Claude, OpenCode, Hermes, Ollama"]
        Agent --> Harnesses
    end

    subgraph Studio["Milestone 2: bastion-studio (Isolated Mini-Rack VM)"]
        API["FastAPI Queue + Exact Dark Crusader DKB2/DKH2 Baker"]
        GPU["Stage-1 Worker: DJ-WKS2 (RTX 5090/4090) when awake"]
        ExtAPI["Stage-1 Fallback: External 3D/Image API when WKS2 asleep"]
        API --> GPU
        API --> ExtAPI
    end

    Core <-->|"LAN mDNS / Tailscale (mTLS + Ed25519)"| Agent
    Core <-->|"Standard SSH"| SSH
    UI <-->|"Signed Atlas Download (.dkb / .dkh)"| API
```

---

## 3. Repository Layout (`C:\Users\djcap\Projects\Bastion`)

```text
Bastion/
├── crates/
│   ├── bastion-proto/        # Wire protocol: QR pairing, PTY frames, completion RPC, telemetry, harness discovery
│   ├── bastion-core/         # Shared Rust engine (UniFFI): VT100/vte, russh, WOL, local shell, DKB2/DKH2 parser & pulse LUTs
│   └── bastion-agent/        # Single-binary Host Agent (Windows ConPTY + Linux/macOS PTY, NVML/sysinfo/NUT, harness scanner)
├── android/                  # Native Kotlin + Jetpack Compose app (Foldable-aware, Keystore Ed25519, Skia/Canvas renderer)
└── studio/                   # Milestone 2: Isolated bastion-studio VM service (FastAPI + exact Antigravity DKB2/DKH2 baker + GPU worker)
```

---

## 4. Three-Milestone Execution Plan

### Milestone 1 — End-to-End Vertical Slice (Fold 8 ↔ DJ-WKS2)
1. **Dev Toolchain Setup on `DJ-WKS2`:** Install Rust (`rustup` + `aarch64-linux-android` target), JDK 21, Android SDK/NDK command-line tools (`sdkmanager` — no bloated IDE required unless desired), and `cargo-ndk`.
2. **`bastion-proto` + `bastion-core` (Rust):**
   - Native `DKB2` / `DKH2` atlas loader + 9-tier violet-white live magic pulse LUTs (ported directly from `Antigravity_Dark-Crusader-Fastfetch/knight_engine.py`).
   - Full VT100/xterm-256/truecolor terminal state machine (`alacritty_terminal` / `vte`).
   - Dual transport: `bastion-agent` encrypted tunnel + plain `russh` standard SSH fallback + mDNS/Tailscale endpoint selector + Wake-on-LAN.
   - Play-Store-safe local Rust shell (`ssh`, `wake`, `ping`, `http`, `lab`, `crusader`, pipes, saved script macros).
3. **`bastion-agent` (Windows + Linux single binary):**
   - `bastion-agent pair` renders a terminal QR code (LAN IP + Tailscale IP + MAC + Ed25519 fingerprint + one-time pairing token).
   - Native Windows ConPTY session multiplexer for **PowerShell 5.1 / pwsh 7 / CMD / WSL2** + live `TabExpansion2` / path completion RPC.
   - Live hardware telemetry (CPU, RAM, RTX 5090/4090 NVML, disks, optional P920 NUT UPS) + passive host harness scanner (`Claude`, `Codex`, `OpenCode`, `Hermes`, `Ollama`, etc.).
4. **`bastion-android` (Kotlin + Jetpack Compose APK on Fold 8):**
   - QR scanner onboarding → Android Keystore Ed25519 keygen → instant paired host card.
   - **60–120 FPS Canvas Dark Crusader renderer** (Braille 2×4 + Hybrid Shaded ASCII + `[m]`/`[p]` toggles, zero pinch-zoom wrap glitches, Fold cover + unfolded dual-layout).
   - Multi-tab terminal with **3-Layer Floating Tab-Complete Bar**, clean `Harnesses: ...` quick-launch bar, and compact mobile prompt composer (`y`/`n`/`Esc`) for CLI harnesses.
   - Live end-to-end verification directly on your **Samsung Galaxy Z Fold 8** against **`DJ-WKS2`** and **`P920`**.

### Milestone 2 — Isolated `bastion-studio` Character Generator Service
1. Package our exact `Antigravity_Dark-Crusader-Fastfetch` pipeline (`synth360.py` / 3D orthographic turntable + `bake_all.py` `DKB2`/`DKH2` + 4-bit magic masks) into a locked-down VM/container on the mini rack.
2. Build the FastAPI job queue + pluggable Stage-1 adapter (`DJ-WKS2` RTX 5090/4090 GPU worker when awake, external 3D/image API when asleep) with automatic temporary artifact cleanup.
3. Wire an in-app **Character Studio** screen in Bastion Android: prompt or upload photo → live job progress → download & equip the new 360° Braille/Hybrid character directly on the phone.

### Milestone 3 — Friends Beta, v1.1 Widgets & Play Store Prep
1. Google Play Internal/Closed Testing track for friends beta + onboarding polish (`winget` / `.msi` installer for `bastion-agent`).
2. **v1.1 Native Black Glass AppWidgets** (Jetpack Glance) — compact host card, multi-node fleet deck, and quick-action pill strip.
3. Evaluate pricing & bolt Google Play Billing credit packs onto `bastion-studio` once tested with real users.

> [!NOTE]
> `DJ-WKS2` currently has Python 3.12, Node.js, and .NET installed, so starting Milestone 1 will install Rust (`rustup`), JDK 21, and Android SDK/NDK command-line tools cleanly onto `DJ-WKS2` before scaffolding `C:\Users\djcap\Projects\Bastion`.
