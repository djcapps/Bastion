# Bastion privacy policy

Android 1.2.0 · December 14, 2026

Bastion connects your Android device directly to computers you choose. The developer, djcapps, operates no Bastion account service or session relay. Bastion has no ads and does not sell your data.

## Pairing a computer

Scan a QR code, choose one image through Android, or paste a pairing link. Camera access is optional. Bastion uses CameraX and ZXing to read QR codes on your phone. Bastion neither saves camera frames nor uploads images. An image you choose remains with its original provider.

Pairing sends a one-time token, your phone model and a public key generated for this installation to the chosen agent. Bastion checks the agent’s TLS certificate against the fingerprint in the invitation. The phone proves its identity with a signature. Its private key stays on the phone. Only use invitations from computers you trust.

Bastion uses an Android Keystore key to encrypt the private key, pairings and cached inventory. Records can include host names, addresses, certificate fingerprints, hardware, operating system, available shells and tools, and a cluster name. Bastion disables Android backup and excludes app data from device transfer.

## Reconnecting and network visibility

While you use the app, Bastion retries saved computers and reacts to network changes. To find a computer after an address change, it can look up a local name derived from the agent’s certificate fingerprint. The agent can advertise its name, operating system, address, port and fingerprint prefix to the local network. Bastion still verifies the full fingerprint before authenticating.

DNS lookups and connection checks contact your resolver or chosen destination. Wake-on-LAN broadcasts the target computer’s MAC address. Other devices on the network may see discovery requests and wake packets. Use a trusted network or private VPN.

## Terminals and workstation data

The paired computer receives terminal input, completion requests and session controls over TLS. It returns shell output and system readings. If configured, the agent fetches Proxmox node and guest details over HTTPS. Its Proxmox token stays on the computer.

Chat displays the current terminal. Commands and prompts go to the program running there. Host programs, including AI clients, may send data to their providers under those providers’ policies. Custom builds with the optional HTTP prompt feature send your model choice and prompt through the agent to a model service on the computer.

Dictation opens your Android speech provider, which may process audio online. Bastion gets text for your review and waits for you to send it. Bastion has no microphone permission. Copy and paste use the Android clipboard. Imported text artwork comes from a file you choose.

## Remote desktop

Remote desktop uses a separate TLS connection to your chosen RDP server. Bastion verifies its certificate fingerprint using information from the paired agent or a match you confirm. The server processes your sign-in, keyboard and pointer input and sends desktop images. Bastion disables RDP clipboard, storage, microphone, audio and printer redirection.

Bastion encrypts your desktop profile, including the address, account name and fingerprint. **Save with device lock** adds an encrypted password protected by device authentication. Credentials can stay in memory for reconnection during a session. Under **Options**, choose **Forget password** or **Forget desktop settings**. Disconnecting can leave your remote account signed in.

## What stays on your phone

Settings, tab details, macros, text artwork and up to 80 local console commands stay in private app storage. Avoid putting secrets in macros or console commands.

Saving remote terminal output is off by default. Under **Memory**, you can save an encrypted copy of displayed text and up to 120 recognized commands per tab. This can include secrets. Choose 1, 7 or 30 days since the last saved change. Bastion checks expiration when opened, while running and when reading the copy. Turn saving off or close the tab to delete it. A disconnected tab may wait to close until the computer reconnects.

**Remove workstation** deletes its local pairing, desktop settings and tab copies. Clear Bastion’s storage in Android Settings or uninstall it to erase all local app records. You will need a fresh invitation to pair again.

## What stays on the computer

Revoke the phone in the agent’s portal to remove its authorization and end its agent sessions. Removing the app alone can leave shells running. The current agent keeps up to 512 KiB of recent output per session in memory. By default, new shells stay open until closed. You can set them to expire 1, 24 or 72 hours after disconnection. A shell exit or agent restart ends the live session.

The computer’s own logs, files, shell history, remote desktop sessions and third-party tools have separate controls. Manage or delete those records on the computer or with the service concerned.

## Earlier versions

Earlier releases such as 1.1.4 used Google ML Kit. That scanner processed images locally and sent installation identifiers, device and app information, scan events, image format and dimensions, timings, sizes and error codes to Google over HTTPS for diagnostics and analytics. See [Google’s ML Kit disclosure](https://developers.google.com/ml-kit/android-data-disclosure) and [data retention policy](https://policies.google.com/technologies/retention).

## Privacy contact

Contact djcapps through [Bastion project issues](https://github.com/djcapps/Bastion/issues). If you installed Bastion from Google Play, you can also use the store listing’s support email. Issues are public. Keep pairing codes, passwords, keys, desktop images and terminal contents private.
