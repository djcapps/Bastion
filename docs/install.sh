#!/usr/bin/env sh
# Bastion Host Agent 1-line installer for macOS & Linux (served from GitHub Pages).
# Usage: curl -fsSL https://djcapps.github.io/Bastion/install.sh | sh
set -eu

REPO="${BASTION_REPO:-djcapps/Bastion}"
OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
ARCH="$(uname -m)"

case "$OS" in
  darwin) OS_TAG="macos" ;;
  linux)  OS_TAG="linux" ;;
  *) echo "Unsupported OS: $OS" >&2; exit 1 ;;
esac

case "$ARCH" in
  x86_64|amd64)  ARCH_TAG="x64" ;;
  arm64|aarch64) ARCH_TAG="arm64" ;;
  *) echo "Unsupported architecture: $ARCH" >&2; exit 1 ;;
esac

ASSET="bastion-agent-${OS_TAG}-${ARCH_TAG}.tar.gz"
RELEASE_PATH="latest/download"
if [ -n "${BASTION_TAG:-}" ]; then RELEASE_PATH="download/${BASTION_TAG}"; fi
URL="https://github.com/${REPO}/releases/${RELEASE_PATH}/${ASSET}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

echo "Downloading ${ASSET} from ${REPO}..."
curl -fsSL "$URL" -o "${TMP}/${ASSET}"
tar -xzf "${TMP}/${ASSET}" -C "$TMP"

BIN="${TMP}/bastion-agent"
if [ ! -f "$BIN" ]; then
  BIN="$(find "$TMP" -type f -name 'bastion-agent*' | head -n 1)"
fi
chmod +x "$BIN"

mkdir -p "${HOME}/.local/bin"
mv "$BIN" "${HOME}/.local/bin/bastion-agent"

echo "Installing background auto-start service..."
"${HOME}/.local/bin/bastion-agent" install

echo "Opening Bastion QR pairing dashboard..."
"${HOME}/.local/bin/bastion-agent" pair --open-portal
