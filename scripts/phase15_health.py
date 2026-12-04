"""Windows: actual loopback requests to one newly packaged Java or Python foundation at a time."""
import argparse
import ctypes
import http.client
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import time
from uuid import UUID

from phase15 import ROOT, resource_gate

PORTS = {"identity-security": 8101, "assistant-conversation": 8102, "task-automation": 8103,
         "ai-intelligence": 8201, "voice-processing": 8202}


def supervise_java(service):
    # This supervisor owns the JVM and shares its dedicated console. No PID is supplied by a caller.
    api = ctypes.windll.kernel32
    ids = (ctypes.c_uint32 * 4)()
    if api.GetConsoleProcessList(ids, len(ids)) != 1 or ids[0] != os.getpid():
        raise RuntimeError("An exclusive supervisor console is required")
    jar = ROOT / "backend" / service / "target" / (service + "-0.0.1-SNAPSHOT.jar")
    if not jar.is_file():
        raise RuntimeError("Package the current service before smoke testing")
    child = subprocess.Popen([shutil.which("java"), "-Xms64m", "-Xmx256m", "-jar", jar],
                             stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    print(child.pid, flush=True)
    sys.stdin.buffer.read()
    if child.poll() is None:
        if api.GetConsoleProcessList(ids, len(ids)) != 2 or set(ids[:2]) != {child.pid, os.getpid()}:
            raise RuntimeError("Unexpected process in isolated JVM console")
        # Close this hidden console exactly as its owning operator would close its window.
        api.GetConsoleWindow.restype = ctypes.c_void_p
        window = api.GetConsoleWindow()
        if not window or not api.FreeConsole() or not ctypes.windll.user32.PostMessageW(ctypes.c_void_p(window), 0x10, 0, 0):
            raise OSError("Could not request graceful JVM shutdown")
    code = child.wait(timeout=15)
    if code not in (0, 130, 0xC000013A):
        raise RuntimeError(f"Unexpected JVM exit {code}")


def listeners(port):
    rows = subprocess.check_output(["netstat", "-ano", "-p", "tcp"], timeout=5, text=True).splitlines()
    return [(cols[1], int(cols[-1])) for row in rows if len(cols := row.split()) == 5
            and cols[0] == "TCP" and cols[3] == "LISTENING" and cols[1].endswith(":" + str(port))]


def verify_http(port, java):
    ids = set()
    checks = [("GET", "/health/live", 200, "UP"), ("GET", "/api/v1/health", 200, "UP"),
              ("GET", "/health/ready", 503, "NOT_READY"), ("GET", "/phase15-absent", 403 if java else 404, None),
              ("POST", "/health/live", 403 if java else 405, None)]
    for method, route, expected, state in checks:
        conn = http.client.HTTPConnection("127.0.0.1", port, timeout=10)
        try:
            conn.request(method, route)
            response = conn.getresponse()
            assert response.status == expected
            assert response.getheader("Cache-Control") == "no-store"
            request = UUID(response.getheader("X-Request-Id"))
            correlation = UUID(response.getheader("X-Correlation-Id"))
            assert request != correlation and not {request, correlation} & ids
            ids.update((request, correlation))
            data = response.read(2049)
            assert len(data) <= 2048
            body = json.loads(data.decode("utf-8"))
            if state:
                assert body == {"status": state}
            else:
                assert response.getheader("Content-Type").split(";")[0] == "application/problem+json"
                assert body["requestId"] == str(request) and body["status"] == expected
        finally:
            conn.close()


def run(service):
    port = PORTS[service]
    print(json.dumps(resource_gate()), flush=True)
    if listeners(port):
        raise RuntimeError("Required loopback port already occupied")
    env = {k: v for k, v in os.environ.items() if not k.upper().startswith(
        ("JARVIS_", "SPRING_", "SERVER_", "GROQ_", "PG", "KAFKA_", "JAVA_TOOL_OPTIONS",
         "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS", "PYTHONPATH"))}
    java = port < 8200
    if java:
        cwd = ROOT / "backend" / service
        startup = subprocess.STARTUPINFO()
        startup.dwFlags |= subprocess.STARTF_USESHOWWINDOW
        proc = subprocess.Popen([sys._base_executable, "-B", __file__, "--supervise-java", service],
                                cwd=cwd, env=env, startupinfo=startup, creationflags=subprocess.CREATE_NEW_CONSOLE,
                                stdin=subprocess.PIPE, stdout=subprocess.PIPE)
    else:
        cwd = ROOT / "python-services" / service
        # EOF signals only this owned Python interpreter. Uvicorn handles its regular interrupt.
        launch = ("import _thread, os, runpy, sys, threading; print(os.getpid(), flush=True); "
                  "threading.Thread(target=lambda:(sys.stdin.buffer.read(),_thread.interrupt_main()),daemon=True).start(); "
                  "runpy.run_module(sys.argv[1],run_name='__main__',alter_sys=True)")
        proc = subprocess.Popen([cwd / ".venv/Scripts/python.exe", "-B", "-c", launch, service.replace("-", "_")],
                                cwd=cwd, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL)
    try:
        owner = int(proc.stdout.readline())
        until = time.monotonic() + 40
        while time.monotonic() < until:
            if proc.poll() is not None:
                raise RuntimeError("Owned service exited during startup")
            seen = listeners(port)
            if seen:
                assert seen == [("127.0.0.1:" + str(port), owner)]
                break
            time.sleep(0.25)
        else:
            raise TimeoutError("Owned listener did not start")
        verify_http(port, java)
    finally:
        if proc.poll() is None:
            proc.stdin.close()
            proc.wait(timeout=18)
        if listeners(port):
            raise RuntimeError("Listener still present after the smoke run")
        if proc.returncode != 0:
            raise RuntimeError(f"Service or supervisor exited {proc.returncode}")
    print(f"PASS {service}: 5 HTTP cases, owned PID {owner} exited {proc.returncode}, listener closed")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("service", choices=PORTS, nargs="?")
    parser.add_argument("--supervise-java", choices=list(PORTS)[:3], help=argparse.SUPPRESS)
    args = parser.parse_args()
    if args.supervise_java:
        supervise_java(args.supervise_java)
    elif args.service:
        run(args.service)
    else:
        parser.error("Select one service")
