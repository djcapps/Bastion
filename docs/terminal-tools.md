# Terminal controls in Bastion 1.2.0

## Physical keyboard

| Shortcut | Result |
| --- | --- |
| Ctrl+T | Open a fresh tab using the same workstation and shell type. From the local console, open a second local console. |
| Ctrl+Shift+T | Open the Deck for the active workstation to choose a different host or shell. |
| Alt+Up | Send the key combination to the workstation, including from Write. |

These tab shortcuts work in a terminal, Write or Chat. Holding T opens one tab per press. A second tab with the same default name gets a number. Tap a tab to return to its process and draft.

A new remote tab starts in the workstation's default directory. If PowerShell is running Codex, Claude, SSH or another program, Ctrl+T starts fresh PowerShell. The shortcut does not replay commands or copy drafts. If the active session is unavailable or the workstation no longer advertises that shell, choose a shell from the Deck. To send the literal Ctrl+T control character to a terminal program, use the on-screen CTRL key and type t in direct input.

## Phone console

Open **Deck options → Local console** to run built-in diagnostics without a remote shell. Enter `help` for the command list. Use Up and Down for history, Left and Right to edit a line, and Home and End to jump to either end. Ctrl+U removes text to the left of the cursor and Ctrl+K removes text to the right. **Write** opens a separate editor. A network check runs off the screen’s input thread, and each tab processes submitted lines in order.

`hosts` lists the saved workstations. `ping Studio` checks a paired machine named Studio at its last working address and configured agent port. An explicit port such as `ping Studio:3389` checks TCP reachability only. Use unique names to distinguish machines. A successful check does not verify the computer’s identity or sign in.

Phone consoles have their own macro buttons for built-in commands. Workstation macros stay on workstation tabs. **Recent** inserts a local command without running it.

## OLED display

The Deck, terminal bars, menus and dialogs use true black backgrounds. The active tab and selected keys have brighter edges. Workstation artwork uses the operating system’s colors. The terminal keeps the colors supplied by each program, and the on-screen keyboard uses its own Android theme.

## Unfolded terminal

The right panel shows the active workstation's colored ASCII logo, host name and operating system above the live readings. Tap the artwork to enlarge it and see the CPU and installed memory. The compact version appears when height is limited, including while the keyboard is open. The panel uses the OS reported by the agent, falling back to the saved host. The existing artwork Off setting hides the logo. On screens narrower than 640 dp, the terminal uses the full width.

## Terminal controls

- Tap the selected tab or hold any tab to rename it or choose a color. Clear the name to restore the default title. Workstation tabs keep their names and colors after reconnecting.
- In the same dialog, choose up to four keys in order. The pins apply to all workstation tabs and appear after Chat. Tap a pinned key in the dialog to remove it.
- Tap a saved macro to inspect the command. Run enters the text at the current cursor and presses Enter. Check the current command line first. Hold a macro to review deletion.
- Tap Chat inside a running Codex or Claude session for larger selectable text, a draft editor and a shortcut back to the latest output. Terminal returns to the normal view. Chat uses the current terminal process. It cannot launch a new AI service or recover text a full-screen program has erased. If you open Chat in a plain shell, Send still submits to that shell. Windows can repeat lines in scrollback when redrawing. A divider marks the current screen.
- In Chat or Write, tap the microphone to dictate using the Android speech provider. Review or edit the text before tapping Send. Audio handling depends on the phone's provider. Bastion has no microphone permission. Drafts stay in memory and can be lost on exit.

See [typing and editing](typing-preview.md) for command completion and [session recovery](terminal-memory.md) for reconnecting or viewing saved output.
