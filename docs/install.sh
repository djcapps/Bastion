#!/usr/bin/env sh
# Install Bastion Agent for this macOS or Linux user.
# curl -fsSL https://djcapps.github.io/Bastion/install.sh | sh
set -eu

fail() { echo "$1" >&2; exit 1; }
case "$(uname -s)" in
    Darwin) os=macos; browser=open ;;
    Linux)  os=linux; browser=xdg-open ;;
    *) fail "Bastion Agent supports macOS and Linux." ;;
esac
case "$(uname -m)" in
    x86_64|amd64) arch=x64 ;;
    arm64|aarch64) arch=arm64 ;;
    *) fail "Bastion Agent requires x64 or ARM64." ;;
esac

asset="bastion-agent-$os-$arch.tar.gz"
release=latest/download
if [ -n "${BASTION_TAG:-}" ]; then release="download/$BASTION_TAG"; fi
url="https://github.com/${BASTION_REPO:-djcapps/Bastion}/releases/$release"

case "$HOME" in /*) ;; *) fail "An absolute home directory is required." ;; esac
home=$(CDPATH= cd -P "$HOME" && pwd)
dir="$home/.local/bin"
[ ! -L "$home/.local" ] && [ ! -L "$dir" ] || fail "$dir is a link."
mkdir -p "$dir"
[ "$(CDPATH= cd -P "$dir" && pwd)" = "$dir" ] || fail "Invalid installation directory."
dst="$dir/bastion-agent"
if [ -L "$dst" ] || { [ -e "$dst" ] && [ ! -f "$dst" ]; }; then fail "Expected a regular file at $dst."; fi
tmp=$(mktemp -d "$dir/.bastion.XXXXXXXX")
[ "${tmp%/*}" = "$dir" ] && [ "$(CDPATH= cd -P "$tmp" && pwd)" = "$tmp" ] || fail "Unexpected staging directory."
trap 'rm -f "$tmp/sums" "$tmp/archive" "$tmp/bastion-agent"; rmdir "$tmp"' EXIT
trap 'exit 1' HUP INT TERM

echo "Downloading and verifying $asset..."
download() { curl -qfgsSL --proto '=https' "$url/$1" -o "$tmp/$2" --connect-timeout 15 --max-time 120; }
download SHA256SUMS.txt sums
expected=$(awk -v asset="$asset" '
    { sub(/\r$/, "") }
    NF == 2 && ($2 == asset || $2 == "*" asset) { count++; hash=$1 }
    END { if (count!=1 || length(hash)!=64 || hash~/[^0-9a-fA-F]/) exit 1; print tolower(hash) }
' "$tmp/sums") || fail "Missing or ambiguous checksum for $asset."
download "$asset" archive
if command -v sha256sum >/dev/null 2>&1; then
    actual=$(sha256sum < "$tmp/archive")
else
    actual=$(shasum -a 256 < "$tmp/archive")
fi
[ "${actual%% *}" = "$expected" ] || fail "Checksum failed for $asset. The installed agent was left in place."

# Extract just the executable into a regular file on the destination filesystem.
[ "$(tar -tzf "$tmp/archive" bastion-agent)" = bastion-agent ] || fail "Missing or duplicate agent in $asset."
tar -xOzf "$tmp/archive" bastion-agent > "$tmp/bastion-agent"
[ -s "$tmp/bastion-agent" ] || fail "Empty agent in $asset."
chmod 755 "$tmp/bastion-agent"
version=$("$tmp/bastion-agent" --version)
if [ -n "${BASTION_TAG:-}" ] && [ "$version" != "bastion-agent ${BASTION_TAG#v}" ]; then
    fail "The agent version does not match $BASTION_TAG."
fi
case "$version" in
    'bastion-agent 1.0.0') legacy=true ;;
    'bastion-agent '[0-9]*) legacy=false ;;
    *) fail "Invalid Bastion Agent executable." ;;
esac

state=${BASTION_DATA_DIR:-$home/.bastion}
fresh=false
[ -e "$state/agent-cert.pem" ] || [ -e "$state/authorized_clients.json" ] || fresh=true
service_running() {
    if [ "$os" = linux ]; then
        pid=$(systemctl --user show -p MainPID --value bastion-agent.service 2>/dev/null || :)
        case "$pid" in ''|0) return 1 ;; *[!0-9]*) fail "Unexpected Bastion service ID." ;; esac
        exe=$(readlink "/proc/$pid/exe") || return 1
    else
        launchctl print "gui/$(id -u)/com.bastion.agent" >/dev/null 2>&1 || return 1
        exe=$(plutil -extract ProgramArguments.0 raw -o - "$home/Library/LaunchAgents/com.bastion.agent.plist") || return 1
    fi
    [ "$exe" = "$dst" ] || fail "The running service uses a different agent."
}
running=false
service_running && running=true
if ! cmp -s "$tmp/bastion-agent" "$dst"; then
    mv -f "$tmp/bastion-agent" "$dst"
    "$dst" install
    # systemd enable --now leaves an already-running binary in memory.
    if [ "$os" = linux ] && "$running"; then systemctl --user restart bastion-agent.service; fi
elif ! "$running"; then
    "$dst" install
fi

tries=0
while [ "$tries" -lt 10 ]; do
    tries=$((tries + 1))
    if [ "$tries" -gt 1 ]; then sleep 1; fi
    service_running || continue
    if [ "$os" = linux ] && { [ -z "${DISPLAY:-}${WAYLAND_DISPLAY:-}" ] || ! command -v xdg-open >/dev/null; }; then
        echo "No desktop detected. Run '$dst pair' in a private terminal when ready to pair."
        exit 0
    elif "$legacy"; then
        # Reopening 1.0 by executable rotates the QR. Reuse its dashboard instead.
        for port in 9845 9846 9847 9848 9849 9850 9851 9852; do
            page="http://127.0.0.1:$port/"
            if curl -qfs --noproxy '*' --max-time 0.25 "$page" | grep -Fq '<title>Bastion | Pair This Machine</title>'; then
                nohup "$browser" "$page" </dev/null >/dev/null 2>&1 &
                exit 0
            fi
        done
    elif [ -s "$state/portal-9842.txt" ]; then
        # Only the agent handles the private dashboard link. Updates retain pending invitations.
        set --
        if "$fresh"; then set -- pair --open-portal; fi
        nohup "$dst" "$@" </dev/null >/dev/null 2>&1 &
        echo "Opening Bastion Agent. Keep the pairing code private."
        exit 0
    fi
done
fail "The background agent has not started. Run '$dst' to open it manually."
