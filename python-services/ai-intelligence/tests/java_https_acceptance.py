"""Explicit two-process Windows fixture. Compile Maven test classes before running."""

import asyncio
import os
import shutil
import subprocess
import xml.etree.ElementTree as ET
from pathlib import Path

import anyio

from native_tls_acceptance import _accept, _resources
from tls_test_workspace import private_root

WORKSPACE = Path(__file__).resolve().parents[3]
TARGET = WORKSPACE / "backend/assistant-conversation/target"
ENTRY = "com.jarvis.conversation.domain.NativeAiHttpsFixture"
CASES = ("accepted", "duplicate", "replay", "wrong-binding", "invalid-grant",
         "wrong-san", "timeout", "connection-failure")


def _classpath():
    report = TARGET / "surefire-reports/TEST-com.jarvis.conversation.domain.AiGenerationTest.xml"
    cp = ET.parse(report).find("./properties/property[@name='java.class.path']").attrib["value"]
    assert all(Path(entry).is_absolute() and Path(entry).is_relative_to(WORKSPACE)
               and Path(entry).exists() for entry in cp.split(os.pathsep))
    assert (TARGET / "test-classes" / Path(*ENTRY.split("."))).with_suffix(".class").exists()
    return cp


def test_lightweight_java_https():
    assert os.name == "nt"
    executable = shutil.which("java.exe")
    assert executable and Path(executable).is_absolute()
    cp = _classpath()
    _resources(2, os.getpid(), floor=1536)
    with private_root() as (directory, files):
        async def java(fixture, python_pid):
            await _run_java(executable, cp, fixture, python_pid)

        _accept(directory, files, os.getpid(), java=java)
    assert not directory.exists()


async def _run_java(executable, cp, fixture, python_pid):
    env = {key: value for key, value in os.environ.items() if key.upper() not in {
        "GROQ_API_KEY", "JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS",
    }}
    child = subprocess.Popen([executable, "-Xms32m", "-Xmx128m", "-cp", cp, ENTRY, str(fixture)],
                             stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL,
                             encoding="ascii", text=True, env=env)
    assert child.stdin is not None and child.stdout is not None
    stopped = asyncio.Event()
    samples = []

    async def sample():
        assert child.poll() is None, "Owned Java process exited"
        samples.extend(await asyncio.to_thread(_resources, 1, python_pid, floor=1024, java_pid=child.pid))

    async def monitor():
        while not stopped.is_set():
            await sample()
            with anyio.move_on_after(1):
                await stopped.wait()

    try:
        async with anyio.create_task_group() as tasks:
            tasks.start_soon(monitor)
            try:
                assert await asyncio.to_thread(child.stdout.readline) == "READY\n"
                print(f"Owned Java fixture PID={child.pid}")
                for case in CASES:
                    child.stdin.write(case + "\n")
                    child.stdin.flush()
                    assert await asyncio.to_thread(child.stdout.readline) == f"PASS {case}\n", case
                    print(f"Java HTTPS PASS {case}")
                await sample()
            finally:
                stopped.set()
    finally:
        child.stdin.close()
        with anyio.CancelScope(shield=True):
            try:
                assert await asyncio.to_thread(child.wait, 6) == 0
            finally:
                child.stdout.close()
    assert samples
    print("Java HTTPS peak Java/Python bytes and minimum available MiB:",
          max(item["javaPeakWorkingSet"] for item in samples),
          max(item["peakWorkingSet"] for item in samples),
          min(item["available"] for item in samples))
