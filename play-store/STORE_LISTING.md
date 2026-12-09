# Bastion

**Short description**

Monitor your servers and open a remote shell from your Android phone.

**Full description**

Bastion connects your Android phone to your Windows, Linux and macOS machines. Run the agent on each computer and scan its QR code or paste the pairing link. Use your home network or connect both devices to the same VPN.

Check CPU, memory and disk usage. View individual GPUs and read UPS status where the hardware supports it. Open Bash, PowerShell or another installed shell. If the connection drops, reconnect to resume a shell while the agent keeps it running. The phone's local console also includes DNS lookup, TCP reachability checks and Wake-on-LAN.

Paired workstations stay in your list while offline. Each one has an ASCII logo for its operating system. Tap it for a larger view and details about the machine. The app includes artwork for Windows, macOS and 38 Linux distributions.

**Release metadata**

| Field | Value |
| --- | --- |
| Version | 1.0.0 |
| Display name | Bastion |
| Application ID | `io.github.djcapps.bastion` |
| Category | Tools |
| Android | 9 or later, arm64-v8a and x86_64 |
| Sideload APK | `bastion-android.apk` |
| Play bundle | `bastion-android.aab` |
| Artwork | `icon-512.png`, `feature-graphic-1024x500.png` |
| Phone screenshots | [Windows readings](screenshots/01-workstation-readings.png) and [pairing setup](screenshots/02-workstation-setup.png) on a Galaxy Z Fold |
| Privacy policy | [Public policy](https://djcapps.github.io/Bastion/privacy.html) |

## Play Console preparation

- Create the app under the application ID above, configure Play App Signing and upload the signed AAB to internal testing. Verify the resulting Play-installed build. [Prepare a release](https://support.google.com/googleplay/android-developer/answer/9859348)
- Add the publisher's support email and privacy policy. Complete the store listing, content rating, target audience and ads declarations. [Store setup](https://support.google.com/googleplay/android-developer/answer/9859152)
- Before moving beyond internal-only testing, complete Data safety for the shipped binary. The bundled QR scanner processes images on the device and sends installation identifiers, device and app information, and scanner usage and performance data to Google. Account for these SDK practices alongside the direct exchanges with user-selected workstations. [ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure) · [Data safety form](https://support.google.com/googleplay/android-developer/answer/10787469)
- Enter repeatable instructions under **App access** so reviewers can exercise the local console and pair with an isolated test workstation. Provide a way to obtain a fresh pairing token throughout review. A saved one-time QR code expires. [Reviewer access requirements](https://support.google.com/googleplay/android-developer/answer/15748846)
- For personal developer accounts created after November 13, 2023, keep at least 12 closed testers opted in continuously for 14 days before applying for production access. [Testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)
