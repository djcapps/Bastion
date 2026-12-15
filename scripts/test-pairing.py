"""Run a locally built host with python scripts/test-pairing.py PATH_TO_BINARY.

Requires Python 3.11+, websockets >= 15 and cryptography >= 40. Uses disposable
keys and loopback ports. No browser, installed service or phone is required.
"""
import asyncio
from contextlib import asynccontextmanager
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import socket
import ssl
import subprocess
import sys
import tempfile
from urllib.error import HTTPError
from urllib.parse import parse_qs, urlsplit
from urllib.request import build_opener, ProxyHandler, Request

from cryptography.hazmat.primitives.asymmetric.ed25519 import Ed25519PrivateKey
from websockets.asyncio.client import connect


def public(key):
    return key.public_key().public_bytes_raw().hex()


@asynccontextmanager
async def agent(binary, directory, pair=False):
    with socket.socket() as host, socket.socket() as page:
        for sock in (host, page):
            sock.bind(("127.0.0.1", 0))
        port, portal = host.getsockname()[1], page.getsockname()[1]
    command = [binary, "--data-dir", str(directory), "serve", "--no-browser",
               "--port", str(port), "--portal-port", str(portal)]
    if pair:
        command.append("--pair")
    origin = f"http://127.0.0.1:{portal}"
    link = directory / f"portal-{port}.txt"
    previous = link.read_bytes() if link.exists() else None
    http = build_opener(ProxyHandler({}))
    with subprocess.Popen(command, cwd=directory, env=dict(os.environ, BASTION_LOOPBACK_ONLY="1"),
                          creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0),
                          stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL) as process:
        try:
            async with asyncio.timeout(30):
                while True:
                    assert process.poll() is None, "fixture agent exited during startup"
                    if link.is_file() and link.read_bytes() != previous:
                        with socket.create_connection(("127.0.0.1", port), .2):
                            break
                    await asyncio.sleep(.1)

            private_url = link.read_text().strip()
            assert private_url.startswith(origin + "/#")
            csrf = private_url.removeprefix(origin + "/#")
            assert re.fullmatch("[a-f0-9]{64}", csrf)
            if os.name == "posix":
                assert not link.stat().st_mode & 0o077
            assert not (directory / "pair-qr.png").exists()
            with http.open(origin, timeout=5) as response:
                assert csrf not in response.read().decode()
                assert "no-store" in response.headers["Cache-Control"]
                assert response.headers["Referrer-Policy"] == "no-referrer"
            for request in (Request(origin + "/api/status"),
                            Request(origin + "/api/regen-qr", b"{}"),
                            Request(origin + "/api/status", headers={
                                "X-Bastion-CSRF": csrf, "Origin": "http://localhost:1"})):
                try:
                    http.open(request, timeout=5).close()
                    raise AssertionError("portal accepted an unauthorized request")
                except HTTPError as error:
                    error.close()
                    assert error.code == 403

            def api(action="status", body=None):
                data = None if body is None else json.dumps(body).encode()
                # Simulate an SSH tunnel with a different browser-side loopback port.
                request = Request(origin + "/api/" + action, data, {
                    "Host": "localhost:19845", "Origin": "http://localhost:19845", "X-Bastion-CSRF": csrf})
                with http.open(request, timeout=15) as reply:
                    result = json.load(reply)
                    assert result["ok"], "portal request failed"
                    return result

            cert = directory / "agent-cert.pem"
            tls = ssl.create_default_context(cafile=str(cert))

            async def login(key, token=None, rejected=False, drop=False):
                async with connect(f"wss://localhost:{port}/ws", ssl=tls, proxy=None,
                                   host="127.0.0.1") as ws, asyncio.timeout(20):
                    challenge = json.loads(await ws.recv())
                    assert challenge["type"] == "auth_challenge"
                    signature = key.sign(bytes.fromhex(challenge["nonce_hex"])).hex()
                    message = dict(type="auth_response", client_pubkey_hex=public(key), signature_hex=signature)
                    if token:
                        message.update(type="pair_request", device_name="Fixture phone", pair_token=token)
                    await ws.send(json.dumps(message))
                    if drop:
                        # Commit first. The phone loses the reply before it can persist success.
                        while not json.loads((directory / "authorized_clients.json").read_bytes())["clients"]:
                            await asyncio.sleep(.01)
                        ws.transport.abort()
                        return
                    result = json.loads(await ws.recv())
                    assert result["type"] == ("auth_error" if rejected else "auth_ok")

            yield api, login
        finally:
            if process.poll() is None:
                process.kill()


def invitation(status, fingerprint):
    link = urlsplit(status["pair_uri"])
    fields = parse_qs(link.query)
    assert link.scheme == "bastion" and link.netloc == "pair"
    assert fields["lan"] == ["127.0.0.1"] and fields["fp"] == [fingerprint]
    assert status["qr_svg"] and 0 < status["expires_in_secs"] <= 600
    token = fields["tok"][0]
    assert status["invitation"] == sha256(token.encode()).hexdigest()
    return token


async def exercise(binary, directory):
    first, second = Ed25519PrivateKey.generate(), Ed25519PrivateKey.generate()
    store = directory / "authorized_clients.json"
    cert = directory / "agent-cert.pem"
    async with agent(binary, directory) as (api, login):
        original = cert.read_bytes()
        fingerprint = sha256(ssl.PEM_cert_to_DER_cert(original.decode())).hexdigest()
        initial = store.read_bytes()
        assert api()["pair_uri"] is None and store.read_bytes() == initial
        stale = invitation(api("regen-qr", {}), fingerprint)
        offer = api("regen-qr", {})
        consumed = invitation(offer, fingerprint)
        await login(second, stale, rejected=True)
        assert api()["invitation"] == offer["invitation"]
        await login(first, consumed, drop=True)
        enrolled = store.read_bytes()
        assert api()["pair_uri"] is None
        assert api()["clients"][0]["invitation"] == offer["invitation"]
        assert store.read_bytes() == enrolled
        print("Cold start, status access, code rotation, certificate pin and lost reply passed.", flush=True)

    async with agent(binary, directory) as (api, login):
        assert cert.read_bytes() == original and api()["pair_uri"] is None
        await login(first, consumed)
        await login(second, consumed, rejected=True)
        assert store.read_bytes() == enrolled, "retry changed the enrollment"
        print("After restart only the original phone could retry a consumed code.", flush=True)

    async with agent(binary, directory, pair=True) as (api, login):
        fresh = api()
        token = invitation(fresh, fingerprint)
        assert token != consumed
        pending = store.read_bytes()
        await login(first, consumed)
        assert store.read_bytes() == pending, "stale retry replaced another phone's invitation"
        await login(second, token)
        roster = api()["clients"]
        assert len(roster) == 2 and len({c["device_name"] for c in roster}) == 1
        assert {c["pubkey_hex"]: c["invitation"] for c in roster} == {
            public(first): offer["invitation"], public(second): fresh["invitation"]}

        replacement = api("regen-qr", {})
        await login(first, invitation(replacement, fingerprint))
        for receipt, removed in [(offer, 0), (replacement, 1)]:
            request = dict(pubkey_hex=public(first), invitation=receipt["invitation"])
            assert api("revoke", request)["removed"] == removed
        await login(first, consumed, rejected=True)
        print("Two same-name phones, stale retry and generation-specific revocation passed.", flush=True)

    async with agent(binary, directory) as (api, login):
        status = api()
        assert cert.read_bytes() == original and status["pair_uri"] is None
        assert [c["pubkey_hex"] for c in status["clients"]] == [public(second)]
        await login(first, rejected=True)
        await login(second)
        print("The surviving phone reconnected without a code. Revocation persisted across restart.")


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="bastion-pairing-test-") as tmp:
        asyncio.run(exercise(str(Path(sys.argv[1]).resolve(strict=True)), Path(tmp)))
