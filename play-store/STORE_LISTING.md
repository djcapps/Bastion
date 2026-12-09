# Bastion

**Short description**

Check workstation storage and GPU memory, then resume your shell from Android.

**Full description**

Bastion connects your phone directly to machines you run. Pair with the workstation’s QR code or paste its pairing URI. Recognize each computer by its operating system and ASCII logo. Tap the logo for a detailed view. Artwork covers Windows, macOS and 38 Linux distributions, including Fedora and Arch. Your paired machines stay on the deck when offline. Read CPU, memory and disk usage. See each GPU separately and check supported UPS readings.

Open Bash, PowerShell or another installed shell on the selected host. Reattach to a running session after losing connectivity with a compatible agent. Use the keyboard, extra keys, completion and macros to continue work. The local diagnostic console provides phone-side network tools.

Keep a compact Bastion mark beside the hostname, show Dark Crusader in shaded ASCII or Unicode Braille, or give the space back to telemetry. Import a local text mark for an individual host.

**Release metadata**

- Display name — Bastion
- Application ID — `io.github.djcapps.bastion`
- Category — Tools
- Android — 9 or newer, arm64-v8a and x86_64
- Sideload asset — `bastion-android.apk`
- Play upload — `bastion-android.aab`
- Artwork — `icon-512.png`, `feature-graphic-1024x500.png`
- Phone captures — `screenshots/`, using an isolated demo host
- [Privacy policy](PRIVACY_POLICY.md)

Existing sideload testers can keep beta.1 installed while pairing the new app. Use a fresh pairing code from the same workstation.

## Play Console preparation

- Create the app under the application ID above, configure Play App Signing and upload the signed AAB to internal testing. Verify the resulting Play-installed build. [Prepare a release](https://support.google.com/googleplay/android-developer/answer/9859348)
- Add the support email monitored by the publisher and the [public privacy policy](https://github.com/djcapps/Bastion/blob/main/play-store/PRIVACY_POLICY.md). Complete the store listing, content rating, target audience and ads declarations. [Store setup](https://support.google.com/googleplay/android-developer/answer/9859152)
- Before moving beyond internal-only testing, complete Data safety for the shipped binary. The bundled QR scanner processes images on the device and sends installation identifiers, device and app information, and scanner usage and performance data to Google. Account for these SDK practices alongside the direct exchanges with user-selected workstations. [ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure) · [Data safety form](https://support.google.com/googleplay/android-developer/answer/10787469)
- Enter repeatable instructions under **App access** so reviewers can exercise the local console and pair with an isolated test workstation. Provide a way to obtain a fresh pairing token throughout review. A saved one-time QR code expires. [Reviewer access requirements](https://support.google.com/googleplay/android-developer/answer/15748846)
- For personal developer accounts created after November 13, 2023, keep at least 12 closed testers opted in continuously for 14 days before applying for production access. [Testing requirements](https://support.google.com/googleplay/android-developer/answer/14151465)
