#!/usr/bin/env bash
set -euo pipefail
# Deploy isolated Bastion Studio container onto a mini-rack VM (Ubuntu/Debian/Fedora with Docker).
# Usage: ./deploy-mini-rack.sh [user@mini-rack-vm]

TARGET="${1:-}"
if [ -z "$TARGET" ]; then
  echo "Usage: $0 user@mini-rack-vm-ip"
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
echo "Syncing bastion-studio to ${TARGET}:~/bastion-studio ..."
ssh "$TARGET" "mkdir -p ~/bastion-studio"
scp "$SCRIPT_DIR/Dockerfile" "$SCRIPT_DIR/docker-compose.yml" "$SCRIPT_DIR/requirements.txt" \
    "$SCRIPT_DIR/baker.py" "$SCRIPT_DIR/server.py" "$SCRIPT_DIR/CascadiaMono.ttf" "${TARGET}:~/bastion-studio/"

echo "Building and starting isolated bastion-studio container..."
ssh "$TARGET" "cd ~/bastion-studio && docker compose up -d --build"
echo "Checking health..."
ssh "$TARGET" "sleep 2 && curl -fsS http://127.0.0.1:9843/v1/health"
echo ""
echo "Bastion Studio live on http://${TARGET#*@}:9843"
