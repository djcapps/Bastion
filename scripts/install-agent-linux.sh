#!/usr/bin/env bash
# Install bastion-agent on Linux (Ubuntu/Debian/Arch/Fedora/Homelab servers)
# Configures ~/.local/bin/bastion-agent + systemd --user service + prints pairing QR.
set -euo pipefail

PORT="${BASTION_PORT:-9842}"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
ROOT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
BIN_SRC="${1:-$ROOT_DIR/target/release/bastion-agent}"
BIN_DST="$HOME/.local/bin/bastion-agent"

if [[ ! -x "$BIN_SRC" ]]; then
  echo "Building bastion-agent (release)..."
  (cd "$ROOT_DIR" && cargo build -p bastion-agent --release)
  BIN_SRC="$ROOT_DIR/target/release/bastion-agent"
fi

mkdir -p "$HOME/.local/bin" "$HOME/.config/systemd/user"
install -m 0755 "$BIN_SRC" "$BIN_DST"

cat > "$HOME/.config/systemd/user/bastion-agent.service" <<EOF
[Unit]
Description=Bastion Zero-Config Host Agent
After=network-online.target tailscaled.service

[Service]
Type=simple
ExecStart=$BIN_DST serve --port $PORT
Restart=always
RestartSec=3

[Install]
WantedBy=default.target
EOF

if command -v systemctl >/dev/null 2>&1; then
  systemctl --user daemon-reload
  systemctl --user enable --now bastion-agent.service || true
  echo "systemd:    bastion-agent.service enabled & started on port $PORT"
  echo "Tip:        run 'sudo loginctl enable-linger $USER' so it stays running after logout"
fi

if command -v ufw >/dev/null 2>&1; then
  echo "Firewall:   sudo ufw allow ${PORT}/tcp comment 'Bastion Host Agent'"
fi

echo ""
"$BIN_DST" pair --port "$PORT"
