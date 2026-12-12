# Bastion architecture and build notes

Bastion is an Android control deck for paired workstations. The Kotlin app displays inventory, live host telemetry and interactive shells. A Rust library connects the app to the host agent and renders terminal and character data through JNI.

## Architecture

```mermaid
flowchart LR
    UI["Android deck and terminal"] --> Core["bastion-core via JNI"]
    UI --> Store["Keystore-protected paired state"]
    Core <-->|"Pinned TLS and Ed25519 device authentication"| Agent["bastion-agent"]
    Agent --> Shell["Installed host shell via ConPTY or POSIX PTY"]
    Agent --> Metrics["Host inventory and telemetry"]
    Shell --> Commands["Installed commands including OpenSSH and OpenCode"]
    Core --> Local["Android diagnostic interpreter"]
```

- **Pairing.** Run `bastion-agent serve --pair` on the workstation. Android scans its QR or accepts the pairing URI. The URI carries the server certificate fingerprint, endpoints and a one-time token. After pairing, the device authenticates with its Ed25519 identity. The agent's certificate stays pinned as endpoints change.
- **Pairing storage.** Android Keystore protects the key that encrypts the device identity and paired workstations. Bastion saves two encrypted copies in its private no-backup directory. A commit marker identifies the last saved version. Updates to the same installation keep the device identity. On the host, the agent locks and atomically replaces its device authorization list when pairing or revoking a phone.
- **Remote terminal.** A tab targets one paired workstation and one installed shell. Typing `ssh user@host` there runs that workstation's OpenSSH client, including its own prompts and known-hosts checks. Shell completion and harness availability depend on the installed host tools.
- **Tab shortcuts.** During a terminal session, the Android activity handles Ctrl+T and Ctrl+Shift+T before the raw input view or Compose editor. A new shell gets its own terminal ID, process and empty draft. It uses the original tab's workstation and shell ID with the host's default directory. No startup command or session history is copied.
- **Session retention.** The agent can keep detached shells alive until closed or expire them after a configured interval. The phone saves tab routing information separately from optional encrypted output. [Session memory](docs/terminal-memory.md) covers expiry and recovery.
- **Android local console.** The restricted interpreter supports `help`, `hosts`, `wake`, TCP `ping`, `dns`, variables, macros and text pipelines with `grep`, `head` and `tail`. Run `help` in the phone tab for the full command list.
- **Telemetry.** The agent reports CPU, RAM, storage, supported GPU information and available UPS readings. Host shells, runtimes and harness discovery run on the workstation.
- **Artwork.** The agent reports the host operating system and the Android client chooses a compact ASCII logo. Tapping it opens a larger version. Both sizes ship with the app. The optional Dark Crusader animation uses local Braille and shaded ASCII atlases.

## Repository layout

| Path | Responsibility |
| --- | --- |
| `android/` | Kotlin and Jetpack Compose phone and foldable UI, secure data storage, Android app packaging |
| `crates/bastion-proto/` | Pairing URI format and connection, PTY, completion and telemetry messages |
| `crates/bastion-core/` | JNI bridge, pinned client, terminal emulation, local diagnostics, Wake-on-LAN and atlas decoding |
| `crates/bastion-agent/` | Workstation process, pairing portal, ConPTY/POSIX PTY, hardware inventory and telemetry |
| `Brand/`, `characters/` | Identity masters and character authoring materials |
| `studio/`, `scripts/` | Authoring tools, atlas conversion and packaging scripts |
| `docs/`, `play-store/` | Download landing page and store materials |

## Building

Run `cargo test --workspace` to exercise the Rust crates. On Windows, `scripts/build-android.ps1` uses cargo-ndk to compile the shared library for arm64-v8a and x86_64, then builds the debug APK. Pass `-Release` for release artifacts. Android unit tests run with `android\gradlew.bat -p android testDebugUnitTest`. Use a disposable agent identity and a test device or emulator for pairing tests.

## Longer-term plans

The authoring pipeline can render turntables and bake DKB2/DKH2 atlases offline. An isolated authoring service, Android home-screen widgets, desktop installers and Play testing tracks are potential future work. The original assets and Studio tooling remain available to artists and maintainers.
