# Terminal typing and editing

These controls are built into Bastion. For an independent test install, the optional typing build uses the package `io.github.djcapps.bastion.typing` with a separate identity and pairing.

## What to try

1. In PowerShell, type **echo bastion**. Tap Backspace once and press Enter. The expected result is **bastio**. A Windows pseudo console translated the old byte 0x08 into Ctrl + Backspace. Bastion now sends 0x7F. Terminal rendering still uses the separate cursor-control byte when it needs to redraw a cell.
2. At a normal PowerShell prompt type **Get-**. Tap **Get-Process**. The line is filled and waits for Enter. The phone console uses its own built-in command list. In common workstation shells, the first few characters match a small local list of commands. Use **Tab** for host completions. Custom prompts may fall back to the shell's own Tab key. The automatic list never looks up typed text on a server. Ordinary live terminal input still goes to the paired host.
3. In a chat or coding assistant, tap **Write**. Use keyboard word predictions, review the result, then tap **Send**. Multiline drafts have a confirmation step. The toolbar's **Append** adds the clipboard at the end of the draft. To paste at the cursor, use the keyboard's paste action. Tapping the terminal returns to direct input. Use direct input for commands and passwords. The keyboard controls spelling, suggestions and learning in Write.
4. Switch tabs and return. Each draft stays in memory with its tab. Closing the tab or ending the app process discards it. Remote drafts are excluded from the phone console’s Recent list. The remote tool may keep its own history. Send submits the text at the remote cursor, including after any text already there.
5. In a workstation session, tap **Alt ↑**. The separate **ALT** and arrow keys also work together. A one-shot modifier clears after the arrow. Try the shortcut in your preferred terminal app since shortcut bindings differ.

## Build

Use the Windows build prerequisites in the repository README. From the root, build the Android native libraries and then the independent typing variant.

```powershell
$env:Path = $env:Path.Replace('"', '')
cargo ndk -P 28 -t arm64-v8a -t x86_64 -o android\app\src\main\jniLibs build --locked -p bastion-core --release
.\android\gradlew.bat -p android :app:assembleTyping :app:testTypingUnitTest :app:lintTyping
cargo test --locked --workspace
```
