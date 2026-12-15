"""Run against a locally built agent: python test-session-resume.py PATH_TO_BINARY.

Requires Python 3.11+, websockets >= 14 and cryptography. All keys and shells
belong to an ephemeral fixture. No existing agent ports or data are used.
"""
import asyncio
import base64
import json
import os
from pathlib import Path
import secrets
import socket
import ssl
import subprocess
import sys
import tempfile
import time
import urllib.error
import urllib.request

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from websockets.asyncio.client import connect


def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


async def send(ws, kind, **fields):
    await ws.send(json.dumps(dict(type=kind, **fields)))


async def receive(ws, kind, sid=None):
    async with asyncio.timeout(18):
        async for frame in ws:
            msg = json.loads(frame)
            if msg["type"] == kind and (sid is None or msg.get("session_id") == sid):
                return msg
    raise AssertionError(f"connection closed waiting for {kind}")


async def shell_input(ws, sid, command):
    raw = (command + "\r").encode()
    await send(ws, "pty_input", session_id=sid, data_b64=base64.b64encode(raw).decode())


async def output_until(ws, sid, marker, offset=0):
    data = bytearray()
    async with asyncio.timeout(20):
        while marker.encode() not in data:
            msg = await receive(ws, "pty_output", sid)
            chunk = base64.b64decode(msg["data_b64"])
            assert msg.get("offset", offset) == offset, "repeated or skipped PTY output"
            offset += len(chunk)
            data.extend(chunk)
            if b"\x1b[6n" in chunk:
                await send(ws, "pty_input", session_id=sid, data_b64="G1sxOzFS")
    return offset


async def exercise(binary, directory):
    first, second = [Ed25519PrivateKey.generate() for _ in range(2)]
    public = lambda key: key.public_key().public_bytes_raw().hex()
    store = directory / "authorized_clients.json"
    env = dict(os.environ, BASTION_LOOPBACK_ONLY="1", NO_PROXY="*")
    flags = getattr(subprocess, "CREATE_NO_WINDOW", 0)
    # Seed the test roster only after this isolated host has its own certificate.
    subprocess.run([binary, "--data-dir", str(directory), "status"],
                   cwd=directory, env=env, creationflags=flags, stdout=subprocess.DEVNULL, check=True)
    token = secrets.token_hex(16)
    store.write_text(json.dumps(dict(clients=[dict(device_name="control", pubkey_hex=public(second), paired_at_unix=1)],
                                     pending_pair=dict(token=token, expires_at_unix=int(time.time()) + 300))))
    # Simulate another application already listening on the preferred HTTP port.
    occupied = socket.socket()
    occupied.bind(("127.0.0.1", 0))
    occupied.listen()
    port, portal = free_port(), occupied.getsockname()[1]
    link = directory / f"portal-{port}.txt"
    http = urllib.request.build_opener(urllib.request.ProxyHandler({}))

    def start_agent():
        return subprocess.Popen([binary, "--data-dir", str(directory), "serve", "--no-browser",
                                "--port", str(port), "--portal-port", str(portal)],
                               cwd=directory, env=env, creationflags=flags,
                               stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    process = start_agent()
    sockets = []
    epochs = []
    async def login(key, pairing=False, rejected=False):
        ctx = ssl.create_default_context(cafile=str(directory / "agent-cert.pem"))
        ws = await connect(f"wss://localhost:{port}/ws", ssl=ctx)
        sockets.append(ws)
        nonce = (await receive(ws, "auth_challenge"))["nonce_hex"]
        fields = dict(client_pubkey_hex=public(key), signature_hex=key.sign(bytes.fromhex(nonce)).hex())
        if pairing:
            await send(ws, "pair_request", device_name="fixture", pair_token=token, **fields)
        else:
            await send(ws, "auth_response", **fields)
        if rejected:
            assert "Unrecognized" in (await receive(ws, "auth_error"))["message"]
        else:
            epochs.append((await receive(ws, "auth_ok")).get("session_epoch"))
        return ws

    async def open_shell(ws, sid):
        await send(ws, "open_shell", session_id=sid, resumable=True, shell_id="cmd" if os.name=="nt" else "bash",
                   cwd=str(directory), cols=100, rows=32)
        await receive(ws, "shell_opened", sid)

    async def wait_ready(previous=""):
        async with asyncio.timeout(30):
            while True:
                assert process.poll() is None, "fixture agent failed to start"
                if link.is_file():
                    url, _, key = link.read_text().strip().partition("/#")
                    number = int(url.removeprefix("http://127.0.0.1:"))
                    assert url == f"http://127.0.0.1:{number}" and len(key) == 64
                    if key != previous:
                        return url, key
                await asyncio.sleep(.1)

    def expect_denied(key=""):
        headers = {"X-Bastion-CSRF": key} if key else {}
        request = urllib.request.Request(page_url + "/api/status", headers=headers)
        try:
            http.open(request, timeout=5).close()
            raise AssertionError("portal accepted a missing or stale key")
        except urllib.error.HTTPError as error:
            error.close()
            assert error.code == 403

    try:
        page_url, csrf = await wait_ready()
        assert page_url != f"http://127.0.0.1:{portal}", "expected a fallback portal"
        occupied.close()
        expect_denied()
        # A scheduled start during a manual session must leave the displayed QR usable.
        existing_store = store.read_bytes()
        existing_link = link.read_bytes()
        duplicate = start_agent()
        try:
            assert duplicate.wait(timeout=10) == 0, "duplicate start failed"
        finally:
            if duplicate.poll() is None:
                duplicate.kill()
                duplicate.wait()
        assert store.read_bytes() == existing_store, "duplicate start changed pairing data"
        assert link.read_bytes() == existing_link, "duplicate start changed the running portal key"
        sid, control = secrets.token_hex(16), secrets.token_hex(16)
        value = secrets.token_hex(8)
        ws = await login(first, True)
        await open_shell(ws, sid)
        if os.name == "nt":
            await shell_input(ws, sid, "set SESSION_MARK=" + value)
            await shell_input(ws, sid, "echo READY%SESSION_MARK%")
            delayed = "ping -n 3 127.0.0.1 >nul & echo AWAY%SESSION_MARK%"
            verify = "echo SAME%SESSION_MARK%"
        else:
            await shell_input(ws, sid, "SESSION_MARK=" + value)
            await shell_input(ws, sid, 'echo READY"$SESSION_MARK"')
            delayed = 'sleep 2; echo AWAY"$SESSION_MARK"'
            verify = 'echo SAME"$SESSION_MARK"'
        offset = await output_until(ws, sid, "READY" + value)
        await shell_input(ws, sid, delayed)
        ws.transport.abort()
        await asyncio.sleep(3)
        ws = await login(first)
        await open_shell(ws, control)
        print("Pair, original shell-local variable, transport drop, reauthentication and fresh shell passed.", flush=True)
        await send(ws, "close_shell", session_id=control)
        await receive(ws, "shell_unavailable", control)
        await send(ws, "attach_shell", session_id=control, after=0)
        await receive(ws, "shell_unavailable", control)
        await send(ws, "attach_shell", session_id=sid, after=offset)
        await receive(ws, "shell_opened", sid)
        offset = await output_until(ws, sid, "AWAY" + value, offset)
        await shell_input(ws, sid, verify)
        await output_until(ws, sid, "SAME" + value, offset)
        other = await login(second)
        await send(other, "attach_shell", session_id=sid, after=0)
        await receive(other, "shell_unavailable", sid)
        await shell_input(other, sid, "exit 1")
        await receive(other, "shell_unavailable", sid)
        await send(other, "close_shell", session_id=sid)
        await shell_input(ws, sid, "exit 7")
        assert (await receive(ws, "shell_closed", sid))["exit_code"] == 7
        await send(ws, "attach_shell", session_id=sid, after=0)
        assert (await receive(ws, "shell_closed", sid))["exit_code"] == 7
        print("Original PTY resumed, detached output replayed once, foreign attach/input/close denied, exit 7 retained.", flush=True)

        # Revocation through the same authenticated loopback portal used by the owner.
        req = urllib.request.Request(page_url + "/api/revoke",
            json.dumps(dict(pubkey_hex=public(first))).encode(), {"X-Bastion-CSRF": csrf})
        with http.open(req, timeout=5) as reply:
            assert json.load(reply)["removed"] == 1
        await receive(ws, "auth_error")
        await login(first, rejected=True)
        await open_shell(other, control)
        old_epoch = epochs[-1]
        process.terminate()
        process.wait(timeout=10)
        process = start_agent()
        page_url, _ = await wait_ready(csrf)
        expect_denied(csrf)
        other = await login(second)
        assert old_epoch and epochs[-1] != old_epoch
        await send(other, "attach_shell", session_id=control, after=0)
        await receive(other, "shell_unavailable", control)
        print("Explicit close confirmed, revocation closed the connection, and agent restart invalidated the old session.")
    finally:
        occupied.close()
        for ws in sockets:
            ws.transport.abort()
        process.terminate()
        process.wait(timeout=10)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="bastion-session-test-") as tmp:
        asyncio.run(exercise(str(Path(sys.argv[1]).resolve()), Path(tmp)))
