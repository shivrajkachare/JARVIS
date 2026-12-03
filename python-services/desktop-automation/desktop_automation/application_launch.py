"""Data-only launch planning. No OS effects or authority are implemented here."""

from dataclasses import dataclass
from hashlib import sha256
from uuid import UUID

APPLICATION_LAUNCH_OPERATION = "desktop.application.launch"
NOTEPAD_TARGET = UUID("00000000-0000-4000-8000-000000000002")
EMPTY_PARAMETERS_DIGEST = sha256(b"{}").hexdigest()


@dataclass(frozen=True, slots=True)
class LaunchPlan:
    operation: str
    target: UUID
    parameters_digest: str
    application: str
    arguments: tuple[str, ...]


def plan_application_launch(
    *, operation: str, target: UUID, parameters_digest: str
) -> LaunchPlan:
    """Map an exact proposed action to a fixed plan, not an execution grant."""
    if type(operation) is not str or operation != APPLICATION_LAUNCH_OPERATION:
        raise ValueError("unsupported launch operation")
    if type(target) is not UUID or target != NOTEPAD_TARGET:
        raise ValueError("unsupported application target")
    if type(parameters_digest) is not str or parameters_digest != EMPTY_PARAMETERS_DIGEST:
        raise ValueError("unsupported launch parameters")
    return LaunchPlan(operation, target, parameters_digest, "notepad.exe", ())
