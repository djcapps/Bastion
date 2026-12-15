# Bastion 1.2.0 Play review

Use this worksheet with the [store copy](STORE_LISTING.md). Local checks cannot establish Google Play approval. Confirm the public policy, app access and final Play Console declarations before submitting.

## Verify the exact binaries

Build the standard signed release with `scripts/build-android.ps1 -Release`. Leave `enableHttpHarness` disabled. Use Python 3.10+, a JDK, Android SDK command-line tools and Build Tools 35.0.0. Set `ANDROID_HOME` or put `apkanalyzer` and `zipalign` on PATH. Set `BUNDLETOOL_JAR` to a local [bundletool-all JAR](https://github.com/google/bundletool/releases) or put `bundletool` on PATH.

```powershell
python scripts/test-verify-play.py
python scripts/verify-play.py android/app/build/outputs/apk/release/app-release.apk android/app/build/outputs/bundle/release/app-release.aab
```

The verifier checks package, version, SDK levels, permissions, optional camera hardware, backup and network policy references, release flags, native library names, ELF architecture and alignment, APK ZIP alignment, bundle configuration and licensing assets. It looks for known ML Kit and optional HTTP prompt markers. `--allow-debug` relaxes the APK debuggable and prompt checks for development. The build script checks signatures separately.

- Confirm Play’s **app signing** certificate can update existing installs. The upload key can differ. Test upgrading a paired 1.1.4 installation without clearing storage. Verify saved computers, aliases, tabs and a successful reconnect. Uninstalling erases phone keys. [Android signing](https://developer.android.com/studio/publish/app-signing)
- Test a Play-installed build, including a fresh start and upgrade on both supported architectures. Exercise scanning, the terminal and RDP on a 16 KiB emulator or device. Archive alignment alone cannot establish runtime support. [Page size guidance](https://developer.android.com/guide/practices/page-sizes)
- Follow **Open downloads** on a clean installation. Verify that the public computer setup instructions, downloads and checksums match the tested agent release.
- Verify target API 36 against the [current requirement](https://support.google.com/googleplay/android-developer/answer/11926878?hl=en). Internet access covers LAN sockets at this target. Revisit runtime permission, denial and revocation before targeting API 37. [Local network permission](https://developer.android.com/privacy-and-security/local-network-permission)
- Confirm the merged permissions are internet, network state and camera, plus AndroidX’s app-specific receiver permission. Deny camera access and pair with **Choose QR image** or **Paste link**. Use the system picker for single images. No broad media, microphone, location, accessibility or VPN access is needed.
- Check that remote control requires an authorized host, the local console runs built-in diagnostics, and the app downloads no Android executables. [Device and network abuse](https://support.google.com/googleplay/android-developer/answer/16559646?hl=en)
- The optional model prompt screen is for explicit local builds with `-PenableHttpHarness=true`. Remote terminals can still run installed programs. Before distributing a generation feature, assess restricted-content prevention and in-app reporting to the developer. [AI-generated content policy](https://support.google.com/googleplay/android-developer/answer/13985936?hl=en)

## Data safety worksheet

Publish [the HTML policy](../docs/privacy.html) at the [listing URL](https://djcapps.github.io/Bastion/privacy.html). Verify the 1.2.0 text loads without sign-in or geographic restrictions, including via **Deck options → Privacy policy** before pairing. Confirm a monitored support contact. [User data policy](https://support.google.com/googleplay/android-developer/answer/10144311?hl=en)

Complete the [Data safety form](https://support.google.com/googleplay/android-developer/answer/10787469?hl=en) across all relevant Play versions and SDKs. Review collection and sharing separately. Off-device transmission counts unless a specific exception applies. Document who can read each flow. Apply the end-to-end encryption exclusion only when access is limited to sender and recipient. A user’s expected action may exempt sharing. It does not automatically exempt collection.

| Flow | What to check in Play Console |
| --- | --- |
| CameraX, ZXing, selected images and artwork | Recognition and imports are local. Only the decoded invitation starts the separate pairing flow. |
| Pairing and reconnection | Phone model, installation public key, signed challenges and initial token go directly to the pinned agent. Review **Device or other IDs** and authentication data for app functionality and security. The agent keeps device authorization until revocation. |
| Terminal and RDP | User-selected computers receive input and session controls. The RDP service processes account details and authentication. Review **User IDs**, **App interactions** and **Other user-generated content**. Check host programs and providers separately. Remote screens and hardware readings travel to the phone. |
| Network diagnostics and discovery | Lookups can expose a host name or certificate prefix. Wake-on-LAN broadcasts a target MAC address. Review **Device or other IDs**, recipients and encryption in transit. The TLS settings for sessions do not cover broadcasts. |
| Speech and clipboard | Android’s speech provider handles audio and returns text. The phone clipboard can hold user-selected content. Verify what crosses app boundaries and whether the action is expected. |
| Older releases | If builds with ML Kit remain in scope, include applicable installation IDs, app interactions and performance diagnostics for analytics. Check the exact SDK against [Google’s disclosure](https://developers.google.com/ml-kit/android-data-disclosure). |

For each reportable type, record purpose, whether it is required for core use, retention and deletion. Include ephemeral processing when the form requires it. Confirm all reportable transfers before claiming encryption in transit. No Bastion account is created. Local deletion, agent revocation and OS sign-out are separate actions.

## App access

**Provision and verify before review.** Supply English instructions and reusable credentials privately in Play Console. Reviewers need reliable access from any location, including when they cannot scan a separate display. Never give reviewers the owner’s private dashboard URL or a general-purpose machine. [Reviewer access requirements](https://support.google.com/googleplay/android-developer/answer/15748846?hl=en)

1. Provide an isolated, disposable workstation with sample data, a non-admin agent and a restricted RDP account. Provide a tested private network route and its access details. Keep the agent, pairing portal and RDP ports private.
2. Provide a stable, authenticated review URL with a way to request a fresh single-use QR code or link for that workstation. Supply the expected computer name and full RDP certificate fingerprint separately. A saved invitation expires and can be consumed only once. Keep credentials and links out of this repository.
3. Verify the complete flow from a clean device outside the host LAN. Repeat with a fresh invitation, including parallel review sessions. Keep reviewer access available without manual approval. If the private route is unavailable to reviewers, resolve access with Play support before submission.

### Reviewer walkthrough

- Tap **Skip for now** and **Local console**, then enter `help`. Return to **Workstations**.
- Use the private access instructions to reach the test environment. Request a fresh invitation at the supplied URL. Tap **Pair workstation** and scan it, pick the QR image or paste the link and confirm. Review the machine’s readings. Tap **Shell** and enter `echo Bastion`.
- Reopen the app. Confirm the computer remains paired. Select **Desktop**. Use the supplied test account. If prompted to check the certificate, compare every SHA-256 digit with the supplied value. Stop on mismatch.
- Test typing, clicking, scrolling and minimizing. Return to the shell tab. Sign out of the remote OS and close the shell. Use **Remove workstation** to remove the phone’s record.

## Console and graphics

- Complete [store setup](https://support.google.com/googleplay/android-developer/answer/9859152?hl=en), including the support email, audience, content rating, ads and app access. Personal accounts created after November 13, 2023 need a [closed test](https://support.google.com/googleplay/android-developer/answer/14151465?hl=en) with at least 12 testers continuously opted in for 14 days before applying for production access.
- Review the 512 × 512 icon and 1024 × 500 feature graphic. Use 2–8 current phone screenshots including 9:16 portrait or 16:9 landscape. Use sample data and keep codes, addresses, credentials and private output out of every asset. Check any additional foldable set separately. [Preview assets](https://support.google.com/googleplay/android-developer/answer/9866151?hl=en)
