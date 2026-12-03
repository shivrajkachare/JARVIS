"""Restricted file-operation planning; no filesystem access or execution authority."""

from dataclasses import dataclass
from hashlib import sha256
import json
import re
from uuid import UUID

CREATE_FOLDER = "desktop.folder.create"
CREATE_EMPTY_TEXT_FILE = "desktop.file.create-empty"
WORKSPACE_TARGET = UUID("00000000-0000-4000-8000-000000000003")
_NAME = re.compile(r"[a-z][a-z0-9_-]{0,31}", re.ASCII)
_RESERVED = {"con", "prn", "aux", "nul"} | {
    f"{prefix}{number}" for prefix in ("com", "lpt") for number in range(10)
}


@dataclass(frozen=True, slots=True)
class FileOperationPlan:
    operation: str
    target: UUID
    relative_path: str
    parameters_digest: str


def _validate(operation: str, relative_path: str) -> None:
    if type(operation) is not str or operation not in (CREATE_FOLDER, CREATE_EMPTY_TEXT_FILE):
        raise ValueError("unsupported file operation")
    if type(relative_path) is not str or not 1 <= len(relative_path) <= 135:
        raise ValueError("invalid relative path")
    parts = relative_path.split("/")
    if not 1 <= len(parts) <= 4:
        raise ValueError("invalid path depth")
    for index, part in enumerate(parts):
        stem = part
        if operation == CREATE_EMPTY_TEXT_FILE and index == len(parts) - 1:
            if not part.endswith(".txt"):
                raise ValueError("only .txt files are permitted")
            stem = part[:-4]
        if _NAME.fullmatch(stem) is None or stem in _RESERVED:
            raise ValueError("invalid path component")


def file_parameters_digest(*, operation: str, relative_path: str) -> str:
    """Hash an exact validated ASCII relative path in canonical JSON form."""
    _validate(operation, relative_path)
    payload = json.dumps({"relativePath": relative_path}, ensure_ascii=True,
                         separators=(",", ":"), sort_keys=True).encode("ascii")
    return sha256(payload).hexdigest()


def plan_file_operation(*, operation: str, target: UUID, relative_path: str,
                        parameters_digest: str) -> FileOperationPlan:
    """Validate a proposed action, not a grant to perform it."""
    if type(target) is not UUID or target != WORKSPACE_TARGET:
        raise ValueError("unsupported workspace target")
    expected = file_parameters_digest(operation=operation, relative_path=relative_path)
    if type(parameters_digest) is not str or parameters_digest != expected:
        raise ValueError("file parameters do not match")
    return FileOperationPlan(operation, target, relative_path, expected)
