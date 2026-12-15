# Session recovery and terminal memory

## Returning to a session

The Workstations screen now has a **Tabs** shortcut. A connected terminal accepts input. **Back to live** returns from scrollback, and **Memory → Reconnect** refreshes the connection to the workstation. A disconnected tab automatically tries to reattach when the host is available. The phone never automatically resends failed input. If a connection goes quiet for six seconds, the phone pings the agent and gives it three seconds to respond before reconnecting.

An ended tab is read-only. **Recover** opens a new shell or a saved-chat picker on the same workstation. Codex uses `codex resume --all` and Claude uses `claude --resume` from the host's default working directory. Availability depends on the host's installed tools, permissions and the tool's own saved history. Use the arrow keys and Enter to select a chat.

## Keeping a shell alive

With workstation agent 1.1.1 or newer, new tabs default to **Until closed**. Locking the screen, switching apps and losing the network do not set an expiry for these tabs. Choose 1, 24 or 72 hours in **Memory** for a finite lifetime while detached. The agent confirms its setting after opening or reattaching. The old agent keeps its fixed one-hour limit. Exiting a process, closing a tab, revoking a device, or restarting the agent can still end the shell.

A disconnected close is queued until reconnection. Close tabs before clearing phone storage, deleting an offline host or uninstalling. Otherwise a pinned shell may remain on the workstation until it exits, the device is revoked or the agent restarts. Existing limits are 16 sessions per owner and 128 per agent. Recent replay is bounded to 512 KiB per session on the new agent.

## Reading saved output

Under **Memory**, saving is off by default for each tab. Select 1, 7 or 30 days for an encrypted local copy of rendered output. The phone checks for changed text about every two seconds and on pause. The checkpoint keeps up to 2,200 lines or 256 Ki characters and up to 120 recognized commands. This is a snapshot. Full-screen apps can replace what is visible and Windows redraws can repeat lines in scrollback. Secret text printed on screen may be included. Unsent Write drafts are held in RAM only.

**Output** searches displayed or saved text. **Commands** recognizes common prompt formats. Tapping a command in a live tab appends it to Write for review. Saved text is never fed back into a terminal automatically. Turning off saving or removing the tab erases the phone copy. Workstation shell history and the AI tools' own chat files are independent.
