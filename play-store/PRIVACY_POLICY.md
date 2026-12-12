# Bastion privacy policy

Terminal tools preview · December 11, 2026.

Bastion connects your Android device directly to workstations you choose. The Bastion project runs no account service or cloud relay. The app contains no ads.

## Pairing and sessions

When you pair a workstation, Bastion sends the pairing token, your device name and a public key to that workstation. Bastion pins the workstation’s certificate and uses an Android Keystore key to encrypt pairing records, including the private key used to authenticate your device. Android app backup is disabled.

The workstation receives your terminal input and returns shell output and system readings to your phone. The local diagnostics console contacts the network destinations you select. Wake-on-LAN sends a wake packet to your network. When you import text art, the Android file picker gives Bastion access to the file you select.

Tapping the microphone in Write or Chat opens your Android speech provider. That provider handles audio under its own settings and may use a network connection. Bastion receives text for you to review. It never records audio or automatically sends the transcript. Chat reads the existing terminal session without contacting a separate AI service. Custom tab names, colors and pinned keys are saved locally.

## Camera and Google ML Kit

The QR scanner uses Google’s bundled ML Kit library to read camera frames on your phone. The images and decoded pairing code stay on the phone during recognition. You can also paste a pairing URI without using the camera.

ML Kit sends operational data to Google over HTTPS for diagnostics and usage analytics. This includes an identifier for the installation, details about the device and app, the scanner version, timings, image format and resolution, input and output sizes, scanner events and error codes. Google describes its handling and retention of this data in its [ML Kit data disclosure](https://developers.google.com/ml-kit/android-data-disclosure) and [data retention policy](https://policies.google.com/technologies/retention).

## Retention and deletion

Pairing records, preferences, tabs, macros, command history and imported text marks are stored in the app’s private storage on your phone. Choose **Remove workstation** to delete its local pairing. Clear Bastion’s storage in Android Settings or uninstall it to delete all of this installation’s local data.

Optional terminal memory is off by default. When you enable it for a workstation tab, Bastion encrypts the displayed output and up to 120 recognized commands on this phone using Android Keystore. Output can include sensitive text. Select 1, 7 or 30 days since the last saved change. Bastion checks for expiration when you open the app, read the record and periodically while running. Turn saving off, close the tab or remove the workstation to delete the copy. Closing a disconnected tab may wait for reconnection.

The workstation keeps your device authorization until you revoke it in the host portal. The updated agent keeps up to 512 KiB of recent output per session in memory. The app asks the agent to keep new shells running until closed, including while your phone is offline. You can instead choose 1, 24 or 72 hours after disconnecting. Older agents use a fixed timeout. A shell exit or agent restart ends the live session. Revoking a device also ends its sessions. Shell history, logs and files saved by programs on the workstation follow that workstation’s settings and can be deleted there.

## Privacy contact

You can reach the Bastion maintainer, djcapps, through [Bastion project issues](https://github.com/djcapps/Bastion/issues). Issues are public. Keep pairing codes, keys and terminal contents private when contacting the project.
