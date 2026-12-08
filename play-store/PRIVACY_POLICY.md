# Bastion Privacy Policy

**Effective Date:** December 7, 2026  
**Contact:** Bastion Maintainer (replace with your support email before publishing)

## 1. Overview
Bastion is a direct, local-first mobile terminal and workstation telemetry deck. We do **not** operate cloud relay servers, user accounts, advertising SDKs, analytics trackers, or crash-reporting telemetry services.

## 2. Information We Do NOT Collect
Bastion does **not** collect, transmit, store, or sell:
- Personal identifiers, names, email addresses, or location data
- Terminal session contents, commands, credentials, or SSH keys
- Host telemetry, IP addresses, or device usage analytics

## 3. On-Device Data & Hardware Keystore
All configuration data stays exclusively on your Android device:
- **Device Ed25519 Identity Key & Saved Host Records:** Encrypted at rest using hardware-backed Android Keystore (AES-256-GCM) and explicitly excluded from Android cloud backup and device transfer (`allowBackup="false"`).
- **Command History & Macros:** Stored locally in private app storage; cleared immediately when you uninstall the app or clear app data.

## 4. Direct Peer-to-Peer Connections
When you pair a workstation or connect to a server, Bastion communicates **directly** over your local network (LAN) or private VPN (such as Tailscale or WireGuard) using:
- Certificate-pinned TLS 1.3 with Ed25519 mutual challenge-response authentication (`bastion-agent`)
- Standard SSH encrypted transport (`russh`)
- Optional self-hosted `bastion-studio` server URL explicitly configured by you

## 5. Permissions
- **Camera (`android.permission.CAMERA`):** Requested only when you tap **Scan QR code** to pair a workstation. Frames are processed strictly on-device via MLKit barcode scanning to extract `bastion://pair?...` URIs. No images or video are saved or transmitted.
- **Network (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`):** Required solely to connect directly to hosts you explicitly add and send local Wake-on-LAN packets.

## 6. Changes
If optional cloud features or paid Studio packs are introduced in a future version, this policy will be updated prior to release.
