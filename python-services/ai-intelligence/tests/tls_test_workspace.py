"""Disposable secrets directory with an atomic private ACL on Windows."""

import csv
import ctypes
import json
import os
import re
import subprocess
from contextlib import contextmanager
from ctypes import wintypes
from pathlib import Path
from tempfile import TemporaryDirectory
from uuid import uuid4


def _powershell(source, *, directory=None):
    env = os.environ.copy()
    if directory is not None:
        env["JARVIS_NATIVE_TLS_ROOT"] = str(directory)
    return subprocess.check_output(
        ["powershell.exe", "-NoProfile", "-NonInteractive", "-Command", source],
        env=env, text=True, timeout=15,
    ).strip()


@contextmanager
def private_root():
    workspace = Path(__file__).resolve().parents[3]
    if os.name != "nt":
        with TemporaryDirectory(dir=workspace) as temp:
            yield Path(temp), set()
        return
    path = workspace / f"native-mtls-{uuid4().hex}.tmp"
    sid = next(csv.reader(subprocess.check_output(
        ["whoami", "/user", "/fo", "csv", "/nh"], text=True, timeout=5).strip().splitlines()))[1]
    assert re.fullmatch(r"S-1-(?:\d+-)+\d+", sid)
    kernel = ctypes.WinDLL("kernel32", use_last_error=True)
    advapi = ctypes.WinDLL("advapi32", use_last_error=True)
    kernel.CreateFileW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, ctypes.c_void_p,
                                  wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE]
    kernel.CreateFileW.restype = wintypes.HANDLE
    kernel.CloseHandle.argtypes = [wintypes.HANDLE]
    kernel.LocalFree.argtypes = [ctypes.c_void_p]
    kernel.LocalFree.restype = ctypes.c_void_p
    advapi.ConvertStringSecurityDescriptorToSecurityDescriptorW.argtypes = [
        wintypes.LPCWSTR, wintypes.DWORD, ctypes.POINTER(ctypes.c_void_p), ctypes.c_void_p
    ]

    class Attributes(ctypes.Structure):
        _fields_ = [("length", wintypes.DWORD), ("descriptor", ctypes.c_void_p), ("inherit", wintypes.BOOL)]

    kernel.CreateDirectoryW.argtypes = [wintypes.LPCWSTR, ctypes.POINTER(Attributes)]

    def hold(directory):
        # Omit FILE_SHARE_DELETE so the open directory cannot be renamed during provisioning.
        handle = kernel.CreateFileW(str(directory), 0x80, 3, None, 3, 0x02200000, None)
        if handle == ctypes.c_void_p(-1).value:
            raise ctypes.WinError(ctypes.get_last_error())
        return handle

    parent = hold(workspace)
    child = None
    created = False
    keys = set()
    try:
        descriptor = ctypes.c_void_p()
        sddl = f"O:{sid}D:P(A;OICI;FA;;;{sid})(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)"
        if not advapi.ConvertStringSecurityDescriptorToSecurityDescriptorW(sddl, 1, ctypes.byref(descriptor), None):
            raise ctypes.WinError(ctypes.get_last_error())
        try:
            attributes = Attributes(ctypes.sizeof(Attributes), descriptor, False)
            if not kernel.CreateDirectoryW(str(path), ctypes.byref(attributes)):
                raise ctypes.WinError(ctypes.get_last_error())
            created = True
        finally:
            kernel.LocalFree(descriptor)
        child = hold(path)
        acl = json.loads(_powershell("""
            $ErrorActionPreference = 'Stop'
            $p = $env:JARVIS_NATIVE_TLS_ROOT
            if ((Get-Item -LiteralPath $p -Force).Attributes -band [IO.FileAttributes]::ReparsePoint) { exit 1 }
            $acl = Get-Acl -LiteralPath $p
            $kind = [Security.Principal.SecurityIdentifier]
            $rules = @($acl.GetAccessRules($true, $true, $kind) | ForEach-Object {
                [ordered]@{sid=$_.IdentityReference.Value;rights=[int]$_.FileSystemRights;
                          allow=$_.AccessControlType -eq 'Allow';inherited=$_.IsInherited}
            })
            [ordered]@{owner=$acl.GetOwner($kind).Value;protected=$acl.AreAccessRulesProtected;rules=$rules} |
                ConvertTo-Json -Depth 4 -Compress
        """, directory=path))
        assert acl["owner"] == sid and acl["protected"]
        assert {rule["sid"] for rule in acl["rules"]} == {sid, "S-1-5-18", "S-1-5-32-544"}
        assert all(rule["allow"] and not rule["inherited"] and rule["rights"] == 2032127 for rule in acl["rules"])
        assert path.resolve(strict=True) == path and not list(path.iterdir())
        yield path, keys
    finally:
        try:
            if child:
                for name in keys:
                    (path / name).unlink(missing_ok=True)
        finally:
            if child:
                kernel.CloseHandle(child)
            try:
                if created:
                    path.rmdir()
            finally:
                kernel.CloseHandle(parent)
