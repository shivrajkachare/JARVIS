"""Explicit Windows-only acceptance. Normal pytest discovery does not open a listener."""

import asyncio
import base64
import ipaddress
import json
import os
import socket
import ssl
import subprocess
import time
from uuid import uuid4

import anyio
import httpx
import jwt
import pytest
from cryptography import x509
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import rsa
from cryptography.x509.oid import ExtendedKeyUsageOID

from ai_intelligence.app import create_app
from ai_intelligence.generation import PATH, GenerationReceiver
from ai_intelligence.generation_security import GenerationSecurity
from ai_intelligence.native_tls import NativeTlsConnector
from ai_intelligence.provider import ProviderOutput
from security_contracts.delegation import tls_context
from test_connector_tls import PEM, issue, write_identity
from test_generation import JournalFixture
from tls_test_workspace import _powershell, private_root


def _resources(samples, pid, *, floor=640, java_pid=None):
    java = f"$j = Get-Process -Id {java_pid}" if java_pid else "$j = $null"
    lines = _powershell(fr"""
        $ErrorActionPreference = 'Stop'
        Get-Counter '\Memory\Available MBytes','\Memory\% Committed Bytes In Use','\Memory\Pages Input/sec' -SampleInterval 5 -MaxSamples {samples} |
        ForEach-Object {{
            $m = $_.CounterSamples
            $p = Get-Process -Id {pid}
            {java}
            [ordered]@{{available=$m[0].CookedValue;commit=$m[1].CookedValue;paging=$m[2].CookedValue;
                       workingSet=$p.WorkingSet64;peakWorkingSet=$p.PeakWorkingSet64;
                       javaPeakWorkingSet=$j.PeakWorkingSet64}} | ConvertTo-Json -Compress
        }}
    """)
    results = [json.loads(line) for line in lines.splitlines()]
    assert len(results) == samples
    print("Native TLS resources:", results)
    assert all(sample["available"] >= floor and sample["commit"] < 85 and 0 <= sample["paging"] <= 50
               for sample in results), f"Acceptance resource gate failed (RAM floor {floor} MiB)"
    return results



def _listening(port):
    output = subprocess.check_output(["netstat", "-ano", "-p", "tcp"], text=True, timeout=6)
    return [(parts[1], int(parts[-1])) for line in output.splitlines() if (parts := line.split())
            and len(parts) == 5 and parts[0] == "TCP" and parts[3] == "LISTENING"
            and parts[1].rsplit(":", 1)[-1] == str(port)]


def test_windows_native_mtls():
    assert os.name == "nt"
    pid = os.getpid()
    _resources(2, pid)
    current_cpu = time.process_time()
    started = time.perf_counter()
    with private_root() as (directory, files):
        _accept(directory, files, pid)
    assert not directory.exists()
    print(f"Native TLS cleanup verified; elapsed={time.perf_counter() - started:.2f}s "
          f"test-process CPU={time.process_time() - current_cpu:.2f}s")


def _accept(directory, files, pid, *, java=None):
    ca, wrong_ca = issue("acceptance CA"), issue("untrusted CA")
    authority = directory / "ca.pem"
    files.add(authority.name)
    authority.write_bytes(ca[0].public_bytes(PEM))

    def identity(label, authority, san, usage, expired=False):
        files.update({f"{label}.crt", f"{label}.key"})
        pair = issue(label, issuer=authority, san=san, usage=usage, expired=expired)
        return pair[0], write_identity(directory, label, pair)

    _, (certificate, private) = identity("server", ca, x509.IPAddress(ipaddress.ip_address("127.0.0.1")),
                                         ExtendedKeyUsageOID.SERVER_AUTH)
    connector = NativeTlsConnector(ca_file=str(authority), certificate=certificate, private_key=private)
    contexts = {"missing": ssl.create_default_context(cafile=str(authority))}
    fingerprints = {}
    for label in ("valid", "wrong-ca", "wrong-san", "expired"):
        service = "voice-processing" if label == "wrong-san" else "assistant-conversation"
        leaf, (cert, key) = identity(label, wrong_ca if label == "wrong-ca" else ca,
                                     x509.UniformResourceIdentifier(f"urn:jarvis:service:{service}"),
                                     ExtendedKeyUsageOID.CLIENT_AUTH, expired=label == "expired")
        contexts[label] = tls_context(server=False, ca_file=str(authority), certificate=cert, private_key=key)
        fingerprints[label] = base64.urlsafe_b64encode(leaf.fingerprint(hashes.SHA256())).decode().rstrip("=")
    signing = rsa.generate_private_key(public_exponent=65537, key_size=2048)
    public = signing.public_key().public_bytes(PEM, serialization.PublicFormat.SubjectPublicKeyInfo)
    subject, session, conversation, message, correlation, slow_message = (str(uuid4()) for _ in range(6))

    def token(fingerprint):
        now = int(time.time())
        return jwt.encode({
            "iss": "native-fixture", "aud": "ai-intelligence", "act": {"sub": "assistant-conversation"},
            "sub": subject, "sid": session, "client_id": "nextjs-bff", "jti": str(uuid4()),
            "scope": "generation.create", "resource": conversation, "cnf": {"x5t#S256": fingerprint},
            "iat": now, "nbf": now, "exp": now + (55 if java else 35),
        }, signing, algorithm="RS256", headers={"kid": "fixture", "typ": "jarvis-delegation+jwt"})

    authority_check = GenerationSecurity(peer=connector.peer, issuer="native-fixture",
                                         trust_expires=time.time() + (120 if java else 60), keys={"fixture": public},
                                         clients=frozenset({"nextjs-bff"}))
    journal = JournalFixture()
    calls = []

    class FakeProvider:
        async def generate(self, request, authorize):
            await authorize()
            calls.append(request.messages[1].text)
            if request.messages[1].text == "synthetic slow TLS turn":
                await asyncio.sleep(1.5)
            return ProviderOutput("synthetic native TLS reply")

    async def policy(grant, turn, phase):
        return grant.subject == subject and grant.session == session and (
            (turn.messageId == message and turn.text == "synthetic native TLS turn")
            or (java is not None and turn.messageId == slow_message and turn.text == "synthetic slow TLS turn")
        )

    app = create_app()
    GenerationReceiver(security=authority_check, journal=journal, provider=FakeProvider(), policy=policy,
                       fingerprint_key=os.urandom(32), concurrency=1).install(app)
    turn = {"schemaVersion": 1, "conversationId": conversation, "messageId": message,
            "correlationId": correlation, "text": "synthetic native TLS turn"}
    port = None

    async def run():
        nonlocal port
        stop = asyncio.Event()

        async def serve(*, task_status):
            await connector.run(app, stop=stop.wait, task_status=task_status)

        async with anyio.create_task_group() as group:
            with anyio.fail_after(5):
                binds = await group.start(serve)
            try:
                assert len(binds) == 1 and binds[0].startswith("https://127.0.0.1:")
                port = int(binds[0].rsplit(":", 1)[-1])
                assert _listening(port) == [(f"127.0.0.1:{port}", pid)]
                print(f"Owned native TLS listener: 127.0.0.1:{port} PID={pid}")
                _resources(1, pid, floor=1024 if java else 640)
                if java is not None:
                    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as refused:
                        refused.setsockopt(socket.SOL_SOCKET, socket.SO_EXCLUSIVEADDRUSE, 1)
                        refused.bind(("127.0.0.1", 0))
                        refused_port = refused.getsockname()[1]
                        assert not _listening(refused_port)
                        accepted = token(fingerprints["valid"])
                        files.add("fixture.properties")
                        (directory / "fixture.properties").write_text(
                            f"origin={binds[0]}\nrefused=https://127.0.0.1:{refused_port}\n"
                            f"conversation={conversation}\nmessage={message}\ncorrelation={correlation}\n"
                            f"slowMessage={slow_message}\naccepted={accepted}\n"
                            f"duplicate={token(fingerprints['valid'])}\ntimeout={token(fingerprints['valid'])}\n"
                            f"wrongBinding={token('wrong-thumbprint')}\nwrongSan={token(fingerprints['wrong-san'])}\n",
                            encoding="ascii",
                        )
                        await java(directory, pid)
                    assert calls == [turn["text"], "synthetic slow TLS turn"]
                    return

                async def post(label, compact):
                    async with httpx.AsyncClient(verify=contexts[label], timeout=2, trust_env=False) as client:
                        headers = {"Idempotency-Key": message, "X-Correlation-Id": correlation,
                                   "X-Client-Cert": fingerprints["valid"], "X-Verified-Service": "assistant-conversation"}
                        if compact is not None:
                            headers["Authorization"] = f"Bearer {compact}"
                        return await client.post(binds[0] + PATH, json=turn, headers=headers)

                bound = token(fingerprints["valid"])
                result = await post("valid", bound)
                assert result.status_code == 200
                assert result.json() == turn | {"text": "synthetic native TLS reply"}
                assert result.headers["X-Correlation-Id"] == correlation
                for label in ("missing", "wrong-ca", "expired"):
                    with pytest.raises(httpx.TransportError):
                        await post(label, bound)
                for label, compact in (("wrong-san", token(fingerprints["wrong-san"])),
                                       ("valid", token("wrong-thumbprint")), ("valid", None),
                                       ("valid", "invalid"), ("valid", bound)):
                    denied = await post(label, compact)
                    assert denied.status_code == 401 and denied.headers["WWW-Authenticate"] == "Bearer"
                    assert turn["text"] not in denied.text
                assert (await post("valid", token(fingerprints["valid"]))).json() == result.json()
                assert calls == [turn["text"]]
                _resources(1, pid)
            finally:
                stop.set()

    try:
        with asyncio.Runner(loop_factory=asyncio.SelectorEventLoop) as runner:
            async def bounded():
                # Leave ten seconds of the HTTPS cap for owned process and listener shutdown.
                async with asyncio.timeout(50 if java else 30):
                    await run()
            runner.run(bounded())
    finally:
        if port is not None:
            assert not _listening(port)
            print(f"Native TLS listener closed: 127.0.0.1:{port}")
