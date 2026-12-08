# Bastion — Google Play Console Launch Sheet

## 1. Store Listing Copy

- **App Name:** `Bastion`
- **Short Description (76 / 80 chars):**  
  `Zero-config homelab terminal, live workstation telemetry, and OLED ASCII deck.`

- **Full Description:**
  > Bastion is a thin, fast mobile command deck and terminal built for developers, sysadmins, and homelab builders.
  >
  > **Zero-Config Host Pairing**
  > Run `bastion-agent serve --pair` on Windows or Linux and scan the QR code. Bastion generates a hardware-backed Android Keystore Ed25519 identity, pins your host's TLS 1.3 fingerprint, and automatically races LAN + Tailscale endpoints for instant failover.
  >
  > **Native 120Hz OLED Terminal**
  > - Full VT100 / xterm-256 / truecolor renderer written in Rust (`libbastion_core.so`)
  > - Multiplexed PowerShell, pwsh, CMD, WSL2, bash, and zsh sessions
  > - Standard SSH fallback for stock Linux servers, NAS units, and routers
  > - Play-Store-safe built-in local shell (`ssh`, `wake`, `ping`, `http`, `lab`)
  > - 3-layer mobile completion bar: live remote tab completion (`TabExpansion2` / path), saved one-tap macros, recent command history, clipboard copy/paste, and compact CLI prompt composer (`y`/`n`/`Esc`)
  >
  > **Live Workstation & Homelab Telemetry**
  > - Real-time CPU, RAM, multi-GPU utilization/thermals/VRAM/watts, disk usage, and UPS status
  > - One-tap Wake-on-LAN
  > - Passive host CLI harness detection (`Codex`, `Claude`, `OpenCode`, `Hermes`, `Ollama`) — zero on-device AI bloat
  >
  > **Pure Black Glass & Foldable-Native**
  > - `#000000` OLED void design crafted for cover screens and unfolded foldables
  > - 60–120 FPS native Braille (`DKB2`) and Hybrid Shaded ASCII (`DKH2`) character deck
  >
  > **Private by Design**
  > No cloud relay, no accounts, no analytics, no ads. Your keys stay sealed in Android Keystore and never leave your device.

- **Category:** Tools (Secondary: Productivity)
- **Tags:** Terminal, SSH, Homelab, Sysadmin, Developer Tools

---

## 2. Google Play Data Safety Form Answers

| Question | Answer |
| :--- | :--- |
| Does your app collect or share any of the required user data types? | **No** |
| Is all of the user data collected by your app encrypted in transit? | **Yes** (direct TLS 1.3 / SSH) |
| Camera permission justification | On-device QR code scanning solely to read local `bastion://pair?...` host pairing payloads |
| Advertising ID (`AD_ID`) | Not used |
| Target Audience | 18+ / General Developers & Sysadmins (Not designed for children) |

---

## 3. Release Artifacts & Graphics (`play-store/`)

- **Signed Play App Bundle:** `play-store/bastion-0.1.0-beta.1.aab` (upload to Play Console → **Testing → Internal testing** or **Closed testing**)
- **Signed Sideload APK (Friends Direct Install):** `play-store/bastion-0.1.0-beta.1.apk`
- **App Icon (512×512 32-bit PNG):** `play-store/icon-512.png`
- **Feature Graphic (1024×500 PNG):** `play-store/feature-graphic-1024x500.png`
- **Phone / Foldable Screenshots:** `play-store/screenshots/`

---

## 4. Friends Beta Checklist

1. **Back up your Upload Keystore OFF this PC** (e.g., encrypted password manager / NAS):
   - `C:\Users\djcap\Projects\Bastion\android\bastion-upload.jks`
   - `C:\Users\djcap\Projects\Bastion\android\keystore.properties`
   *(Never commit either file to git — both are already in `.gitignore`.)*
2. Host `PRIVACY_POLICY.md` at a public HTTPS URL (e.g., GitHub Pages or your domain) and paste that URL in Play Console → **App content → Privacy policy**.
3. Upload `bastion-0.1.0-beta.1.aab` to **Internal testing** first (live in minutes for up to 100 invited Google accounts), then promote to **Closed testing** (12 testers for 14 days if using a personal Google Play developer account).
4. Share `bastion-agent.exe` / `install-agent-windows.ps1` / `install-agent-linux.sh` with friends so they can run `bastion-agent serve --pair --open-qr` and scan straight into Bastion.
5. **Drop in Codex ASCII Art anytime:**
   ```powershell
   python studio/import_ascii.py --id my_knight --name "My Knight" --input characters/codex/my_knight/ --magic umbral_violet --sync-android
   .\scripts\build-android.ps1 -Release
   ```
