# Remote desktop in Bastion

## Connect a workstation

1. Pair once. On Deck, select the saved machine and tap **Desktop**, or tap **RDP** in its terminal tab. Pairing survives app restarts. Reopening a machine restores its existing window if present.
2. Check the destination under **Options**. Choose a known address or enter a hostname or private address. The default port is the advertised RDP port or 3389.
3. **Certificate from paired agent** means Bastion has an expected fingerprint. Inspect it in **Options**. If prompted to **Check certificate**, [verify the listener](#verify-the-listener) first.
4. For **NLA**, enter the workstation username and password. Use `DOMAIN\user` with the domain field empty, a username plus **Domain (optional)**, or a UPN such as `user@example.org`.
5. Optionally select **Save with device lock**. Tap **Connect** and confirm any device prompt. Choose **Unlock and connect** for later visits. Pairing alone never signs you in to the desktop.

Use an existing RDP service reachable directly over TCP on a private LAN, Tailscale or VPN. The agent leaves the firewall and access policy unchanged. Deck can open a saved desktop while the agent is offline.

- **Windows** requires a [host-capable edition and permitted account](https://learn.microsoft.com/en-us/windows-server/remote/remote-desktop-services/remotepc/remote-desktop-allow-access). Windows Home cannot host incoming RDP. Use the account password. A Windows Hello PIN unlocks the workstation locally.
- **Linux** needs an existing service. For GNOME Desktop Sharing, use the credentials shown in the desktop sharing settings. [xrdp](https://www.xrdp.org/) needs a desktop backend and may start a separate graphical session.
- Choose **TLS only** explicitly for a server configured without NLA. The username is optional and the server may show its own sign-in screen. Password saving is available only with NLA.

## Verify the listener

A QR code may include an `rdp` port. An authenticated agent snapshot can deliver the listener’s SHA-256 certificate fingerprint to an already paired phone. Agent and listener certificates are separate. Bastion accepts an initial pin from the agent only for a known address and the reported port. It checks that pin on every connection. A new report cannot replace an existing pin.

Tap **Check certificate** for manual verification. Obtain the actual RDP leaf certificate through the workstation console or an independently authenticated administrator. Compare **all 64 SHA-256 digits** before choosing **Fingerprints match**. Stop if unsure. For an exported PEM certificate run the following command. Add `-inform DER` for a binary export. A SHA-1 thumbprint will differ.

```sh
openssl x509 -in listener.pem -noout -fingerprint -sha256
```

**Certificate changed** blocks login. Investigate independently. After a verified rotation, choose **Forget desktop settings** on that warning and confirm. This clears the saved password, pin and preferences. In the same window, check the address and security mode, then choose **Check certificate**. Bastion checks the failed listener without credentials and ignores agent fingerprints until you verify the new pin manually.

### Agent configuration and address selection

At startup, the Windows agent can read the enabled RDP-Tcp binding and hash its public certificate. On Linux, the agent can read the port and public fingerprint from an active GNOME Desktop Sharing session on the same user bus. It leaves sharing settings untouched. An explicit port or fingerprint overrides GNOME discovery. If Desktop Sharing starts later, restart the agent or verify manually.

For manual configuration set `BASTION_RDP_CERT_SHA256` to the verified hex digest with optional colons. `BASTION_RDP_PORT` accepts 1–65535 and defaults to 3389 for an explicit digest. Restart the agent after changes. A port hint alone establishes no trust.

With the default address and an agent-provided pin, Bastion follows route changes while the paired identity, fingerprint and port match. It tries the last successful desktop route if still known, then the last working agent address, Tailscale, LAN and the original profile address, skipping duplicates. It tries the next route only when the current one is unavailable before certificate verification. Manually pinned and custom destinations stay fixed. Editing a saved endpoint requires fresh verification.

## Use the window

Narrow screens open maximized. Drag a floating title to move the window or snap it to the top to maximize. Drag an edge or corner to resize. Use the square or overlapping squares to maximize or float. In narrow live windows find these actions under **Desktop options**.

- **Minimize desktop** leaves an **RDP** chip. Tap it to restore. Switching machines minimizes the previous desktop. Back exits fullscreen to maximized, then minimizes.
- **Disconnect** ends the connection. The close button also removes the window. The host controls session retention. Neither action sends an OS sign-out.
- The terminal stays open underneath. Tap its exposed area beside a floating desktop to type there. Tap or click inside the desktop to return focus. Maximizing or entering fullscreen requests keyboard focus unless another editor owns it. Mouse hover moves the pointer without taking focus.

### Touch, mouse and keyboard

Use the touch or mouse icon to switch modes. Bastion remembers the selection per machine. **Desktop options → Gesture guide** shows the controls.

| Input | Action |
| --- | --- |
| Direct touch | Tap to click, drag to select, or hold to right-click. A nearby second tap targets the same pixel so the host can recognize a double-click. |
| Trackpad | Slide slowly for precision or faster to cross the screen. Tap to click. Hold and move to drag. At higher zoom the view follows the pointer near the edges. |
| Two fingers in either mode | Tap briefly to right-click. Slide vertically or horizontally to scroll at normal scale. Pinch around the target to zoom up to 5×. Slide while zoomed to pan. Use **Reset zoom** to return to fit. |
| Physical mouse | Hover, left, middle and right buttons, drag and both wheel axes work in either mode. Mouse and direct clicks ignore the margins outside the picture. |

**Show remote keyboard** opens the Android keyboard. A scrollable shortcut row appears with the keyboard, or choose **Extended keys** to keep it visible. It includes Esc, arrows, Win, Alt+Tab, Ctrl+Alt+Del and F1–F12. Ctrl+C and Ctrl+V act on the remote clipboard.

Physical keys use scan codes where available, so check the workstation keyboard layout. Android input methods (IMEs) send committed Unicode text, which requires server support. A click, shortcut or hardware key finishes pending composition before moving on. Losing focus releases held inputs and invalidates old IME callbacks. Covered terminal editors defer autofocus.

Bastion labels window controls, shortcuts and **Show remote keyboard** for TalkBack. While the trackpad cursor is visible, **Click at pointer** and **Right-click at pointer** are also available. Maximized and fullscreen windows hide the underlying Compose controls from accessibility navigation. The desktop image carries no remote accessibility tree.

## Saved logins and recovery

- For one visit, choose **Use another password** and leave replacement off. **Replace saved password after sign-in** requires successful NLA login. Rejection preserves the previous login. **Restore saved settings** recovers a stored profile. **Forget password** keeps the pin and preferences. Removing the machine also clears the desktop record and key.
- Android Keystore protects profiles bound to the machine ID and agent certificate. A second AES-GCM layer uses an authentication-bound key per machine. It binds the saved password to the original endpoint, account, mode and pin. Route changes preserve this binding. Bastion requests screen capture protection (`FLAG_SECURE`) while setup or a desktop is visible.
- **Retry interrupted sessions** allows up to three reconnects after loss of a live connection, delayed by 1, 2 and 4 seconds. The retry budget resets after 30 seconds of stable service. Credentials stay in memory during recovery. **Cancel** or close to stop. Certificate errors, failed or interrupted authentication and session takeovers halt recovery. Process death ends the connection.
- Input never carries over to a new connection. If the queue fills and **Input stopped** appears, check what arrived before reconnecting and sending smaller batches.

Both modes require TLS 1.2 or newer. Bastion checks certificate dates, server purpose and the exact leaf pin. NLA uses CredSSP with NTLM. This build excludes Kerberos, RD Gateway, legacy RDP security, automatic security downgrades, shared clipboard, drives, printers, smart cards, USB, microphone and audio. The native build disables FreeRDP’s internal transport retry to avoid resubmitting a rejected login.

## Display and diagnostics

**Fit window** scales locally and requests a remote resize after 300 ms of stable layout with the Android keyboard hidden. Servers without display control keep the negotiated dimensions. Fit targets up to a 1080p pixel budget on metered links and 4K otherwise. Fixed choices range from 720p to 4K. Presentation caps are 30 fps on metered links and 60 otherwise. Minimized or paused windows detach their rendering surface and request output suppression where supported.

**Video mode · H.264 (experimental)** is off by default. Enabling it offers H.264 when FreeRDP detects Android MediaCodec support. The server selects the codec. If the display freezes, disable video mode and reconnect. **Desktop options → Diagnostics** shows dimensions, the last observed codec and decoder or the GDI/RDPGFX pipeline, posted fps, aggregate KiB/s, connection duration and retries.

## Build locally

Use JDK 21, Android SDK 36, Build Tools 35.0.0, NDK r27c (`27.2.12479018`), Rust and `cargo-ndk`. Build RDP first from the repository root in Linux x86-64 or WSL with Git, tar, GNU sed, make, Perl, CMake 3.28 and Ninja. Set `ANDROID_NDK_ROOT` to the **Linux** NDK.

```sh
bash scripts/build-rdp.sh
```

The script checks exact [FreeRDP 3.34.2](https://github.com/FreeRDP/FreeRDP/releases/tag/3.34.2) and [OpenSSL 3.5.10](https://github.com/openssl/openssl/releases/tag/openssl-3.5.10) commits, builds `libbastion_rdp.so` for both ABIs and copies licenses to `assets/rdp-notices`. Use a dedicated directory if overriding `BASTION_RDP_BUILD`. Rerun after native RDP changes.

In the same checkout on Windows, select the **Windows** NDK with `ANDROID_NDK_HOME`. The PowerShell script builds the Rust JNI libraries and debug APK.

```powershell
rustup target add aarch64-linux-android x86_64-linux-android
.\scripts\build-android.ps1
.\android\gradlew.bat -p android :app:assembleTyping :app:assembleDebugAndroidTest
.\android\gradlew.bat -p android :app:testDebugUnitTest :app:testTypingUnitTest :app:testReleaseUnitTest :app:lintDebug :app:lintTyping :app:lintRelease
cargo test --workspace --locked
```

The typing variant (`io.github.djcapps.bastion.typing`) has separate pairing data. To build its test APK separately, pass `-PtestTyping=true :app:assembleTypingAndroidTest` to Gradle. The window fixture is available in debug builds and in typing builds compiled with that flag. Leave the flag off in builds for ordinary use.

## Instrumentation

Install the debug and debug-androidTest APKs on a disposable emulator. Replace `EMULATOR` with its serial. The default run needs no external service. It checks encrypted storage, session reuse, cleanup, Android input and omission of username and domain from the initial X.224 packet over loopback.

```sh
adb -s EMULATOR shell am instrument -w io.github.djcapps.bastion.test/com.bastion.app.rdp.RdpInstrumentation
```

Success ends with `INSTRUMENTATION_CODE: -1`. Insert options before the runner name. For full session tests use only an isolated, nonuniform 1280×800 test display with a loopback listener. Replace `HEX` with its independently verified uppercase SHA-256 digest without separators. Both TLS and NLA runs check unknown and changed pins and require fresh frames on 12 surface replacements over one live connection.

```sh
adb -s EMULATOR reverse tcp:33985 tcp:33985
adb -s EMULATOR shell am instrument -w -e pin HEX -e window 1 io.github.djcapps.bastion.test/com.bastion.app.rdp.RdpInstrumentation
```

| Option | Fixture and checks |
| --- | --- |
| `-e pin HEX` | Enables the TLS fixture on port 33985 unless NLA is selected. |
| `-e certificateOnly 1` | With an independent pin, request the listener certificate, compare it and exit before login. Use a loopback mapping on 33985 or, with `-e nla 1`, 33986. This mode sends no account or password and uses no credential provider. |
| `-e window 1` | With the TLS pin, tests a debug-only Compose window, fullscreen and terminal focus, hardware keys, IME, shortcut row, touch, mouse, wheels and trackpad. Without fallback it also verifies manual recovery from a stale agent fingerprint. |
| `-e fallback 1` | Add to the TLS window run. Keep the 33985 reverse. Leave emulator port 33988 closed and expose the same pinned fixture on the emulator host’s loopback port 33988. The window must advance from `127.0.0.1` to `10.0.2.2`. Do not reverse 33988. |
| `-e exercise 1` | With a pin, sends Ctrl and each main mouse button at (705,725), then samples five seconds of traffic. Keep that point clear. |
| `-e video 1` | Requests experimental video in the native connection test. Check the observed codec separately. |
| `-e nla 1` | With a pin, reverse ports 33986 and 33987 instead. Use a disposable `test` account on 33986 and a one-shot provider of its 32 random password bytes on 33987. Expect an empty-password rejection then a valid login. |
| `-e recentUnlock 1` | Authenticate a screen-locked test device within 30 seconds of the run. Checks the password key. With NLA, replaces the empty-password test with save, rejected replacement, unlock cancellation, reuse and forget. |

For the window test, start an X11 event probe on the disposable display. On a Unicode-capable server, verify `v`, F8, `qz`, Backspace, Delete and Escape. Expect a left click at (705,725), right and middle at (745,725), both scroll axes and a click and drag at the reported trackpad coordinates. Verify all buttons are released. Never use real credentials or a working desktop for these tests.

## Physical acceptance checklist

- [ ] Use authorized private Windows and Linux endpoints. Verify agent-provided and manual pins independently. Check correct credentials, rejection, a certificate change, an unavailable host and cancellation.
- [ ] Start a long-running command on a paired host, record the terminal tab, directory and scrollback, and open RDP. Repeated opens should reuse the same connection.
- [ ] Exercise drag, resize from all sides, top snap, maximize, fullscreen, minimize and restore with Gboard and Samsung Keyboard visible. Rotate, fold and unfold, use split screen and cycle through Home and recent apps.
- [ ] Verify left, middle, right, wheel, drag, touch gestures, zoom, panning and letterbox exclusion. Check direct double taps, trackpad precision and TalkBack actions. Test a physical Bluetooth or USB keyboard, including Ctrl+T in each destination. Cross the window boundary with buttons held and change focus with modifiers held.
- [ ] Switch Wi-Fi to cellular and back over the intended VPN. Interrupt and restore the VPN. Check the next route, bounded retries, no stale keystrokes and no duplicate windows. Verify the host's actual session identity independently.
- [ ] Test fit mode against a display-control server, then fixed 1080p and 4K where supported. Compare requested and applied dimensions. Check H.264 on and off. Measure latency, presentation rate, throughput, memory, battery and thermal behavior on the Fold.
- [ ] Disconnect the desktop, resume typing in the original terminal, and verify its command, history and directory. Confirm pairing after restart, saved-password unlock, forget and machine removal on a device with a screen lock.
