"""Manual, opt-in single-request Groq acceptance through the JARVIS adapter."""

import asyncio
import getpass
import logging
import sys
import time
import warnings
from contextlib import aclosing

from .provider import ProviderFailure, ProviderInput, PromptMessage

MODEL = "openai/gpt-oss-20b"
MAX_COMPLETION_TOKENS = 128
OPT_IN = "--allow-external-api-call"

_FAILURES = {
    "PROVIDER_AUTHENTICATION_FAILED": "Authentication or model access denied. Check the key and project model permissions.",
    "PROVIDER_RATE_LIMITED": "Rate limit reached. Check the organization quota in Groq Console.",
    "PROVIDER_TIMEOUT": "The request timed out.",
    "PROVIDER_CREDENTIAL_UNAVAILABLE": "The API key format was rejected locally.",
    "INVALID_PROVIDER_RESPONSE": "Groq returned an invalid or incomplete generation.",
}


async def run_once(key, *, transport=None):
    from .groq_provider import ProviderSettings, create_provider

    settings = ProviderSettings(provider="groq", external_disclosure=True, model=MODEL,
                                max_completion_tokens=MAX_COMPLETION_TOKENS, timeout=6, max_attempts=1)
    request = ProviderInput((
        PromptMessage("system", "Give a plain text answer of one or two words."),
        PromptMessage("user", "What is two plus two?"),
    ), MAX_COMPLETION_TOKENS)

    async def allow_synthetic_prompt():
        pass

    async with aclosing(create_provider(settings, environment={"GROQ_API_KEY": key}, transport=transport)) as provider:
        started = time.perf_counter()
        result = await provider.generate(request, allow_synthetic_prompt)
        return result, round((time.perf_counter() - started) * 1000)


def main(argv=None):
    if list(sys.argv[1:] if argv is None else argv) != [OPT_IN]:
        print(f"No request sent. Use {OPT_IN} to send one synthetic request.", file=sys.stderr)
        return 2
    if not sys.stdin.isatty() or not sys.stderr.isatty():
        print("Use an interactive terminal with secure password entry.", file=sys.stderr)
        return 2

    logging.disable(logging.CRITICAL)
    try:
        with warnings.catch_warnings():
            # Abort before getpass can fall back to echoed input.
            warnings.simplefilter("error", getpass.GetPassWarning)
            key = getpass.getpass("Groq API key (hidden): ")
        try:
            result, elapsed = asyncio.run(run_once(key))
        finally:
            del key
    except (EOFError, KeyboardInterrupt, getpass.GetPassWarning):
        print("Smoke test cancelled or secure entry unavailable.", file=sys.stderr)
        return 2
    except ProviderFailure as failure:
        print(_FAILURES.get(failure.code, "Groq smoke test did not complete."), file=sys.stderr)
        return 1
    except Exception:
        print("Groq smoke test did not complete.", file=sys.stderr)
        return 1

    print(f"PASS {MODEL} | latency_ms={elapsed}")
    if result.usage is None:
        print("Token usage unavailable.")
    else:
        print("Tokens (prompt/completion/total): " + "/".join(
            str(value) if value is not None else "unavailable" for value in (
                result.usage.prompt_tokens, result.usage.completion_tokens, result.usage.total_tokens,
            )))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
