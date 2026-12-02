import asyncio
import getpass
import json
from types import SimpleNamespace

import httpx
import pytest

from ai_intelligence import groq_smoke as smoke
from ai_intelligence.provider import ProviderFailure


def test_single_synthetic_request_and_usage():
    calls = []

    def reply(request):
        calls.append(request)
        body = json.loads(request.content)
        assert body["model"] == smoke.MODEL
        assert body["max_completion_tokens"] == 128
        assert [m["role"] for m in body["messages"]] == ["system", "user"]
        assert body["messages"][1]["content"] == "What is two plus two?"
        return httpx.Response(200, json={
            "id": "fixture", "object": "chat.completion", "created": 1, "model": smoke.MODEL,
            "choices": [{"index": 0, "finish_reason": "stop", "message": {"role": "assistant", "content": "Four."}}],
            "usage": {"prompt_tokens": 17, "completion_tokens": 2, "total_tokens": 19},
        })

    result, elapsed = asyncio.run(smoke.run_once("synthetic-fixture-key", transport=httpx.MockTransport(reply)))
    assert len(calls) == 1
    assert result.text == "Four."
    assert result.usage.total_tokens == 19
    assert elapsed >= 0


@pytest.mark.parametrize(("status", "code"), [
    (401, "PROVIDER_AUTHENTICATION_FAILED"),
    (403, "PROVIDER_AUTHENTICATION_FAILED"),
    (429, "PROVIDER_RATE_LIMITED"),
    ("timeout", "PROVIDER_TIMEOUT"),
    ("connection", "PROVIDER_UNAVAILABLE"),
    (200, "INVALID_PROVIDER_RESPONSE"),
])
def test_failure_is_redacted_and_never_retried(status, code):
    calls = []

    def reply(request):
        calls.append(request)
        if status == "timeout":
            raise httpx.ReadTimeout("synthetic private detail", request=request)
        if status == "connection":
            raise httpx.ConnectError("synthetic private detail", request=request)
        return httpx.Response(status, json={"error": {"message": "synthetic private detail"}},
                              headers={"retry-after": "0"})

    with pytest.raises(ProviderFailure, match=code) as failure:
        asyncio.run(smoke.run_once("synthetic-fixture-key", transport=httpx.MockTransport(reply)))
    assert len(calls) == 1
    assert "synthetic" not in str(failure.value)


def test_cli_checks_opt_in_and_secure_terminal_before_asking_for_key(monkeypatch, capsys):
    def forbid(*_):
        pytest.fail("credential prompt must remain closed")

    monkeypatch.setattr(smoke.getpass, "getpass", forbid)
    assert smoke.main([]) == 2
    monkeypatch.setattr(smoke.sys, "stdin", SimpleNamespace(isatty=lambda: False))
    assert smoke.main([smoke.OPT_IN]) == 2
    assert "interactive terminal" in capsys.readouterr().err


def test_cli_aborts_if_getpass_would_echo(monkeypatch, capsys):
    import warnings

    monkeypatch.setattr(smoke.sys, "stdin", SimpleNamespace(isatty=lambda: True))
    monkeypatch.setattr(smoke.sys.stderr, "isatty", lambda: True)
    monkeypatch.setattr(smoke.logging, "disable", lambda _: None)

    def fallback(*_):
        warnings.warn("echo fallback", getpass.GetPassWarning)
        pytest.fail("warning did not stop echoed fallback")

    monkeypatch.setattr(smoke.getpass, "getpass", fallback)
    assert smoke.main([smoke.OPT_IN]) == 2
    assert "secure entry unavailable" in capsys.readouterr().err
