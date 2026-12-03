"""Pure planning for a single bounded screen capture; no OS access."""
from dataclasses import dataclass
from hashlib import sha256
from uuid import UUID

SCREEN_CAPTURE_OPERATION = "desktop.screen.capture"
PRIMARY_SCREEN_TARGET = UUID("00000000-0000-4000-8000-000000000004")
PARAMETERS_DIGEST = sha256(b"{}").hexdigest()
MAX_WIDTH = 1920
MAX_HEIGHT = 1080
MAX_RGB_BYTES = MAX_WIDTH * MAX_HEIGHT * 3


@dataclass(frozen=True, slots=True)
class CapturePlan:
    operation: str
    target: UUID
    parameters_digest: str
    max_width: int
    max_height: int
    max_rgb_bytes: int


def plan_screen_capture(*, operation: str, target: UUID,
                        parameters_digest: str) -> CapturePlan:
    """Return a proposed plan, never permission to capture a screen."""
    if type(operation) is not str or operation != SCREEN_CAPTURE_OPERATION:
        raise ValueError("unsupported screen operation")
    if type(target) is not UUID or target != PRIMARY_SCREEN_TARGET:
        raise ValueError("unsupported screen target")
    if type(parameters_digest) is not str or parameters_digest != PARAMETERS_DIGEST:
        raise ValueError("unsupported screen parameters")
    return CapturePlan(operation, target, parameters_digest,
                       MAX_WIDTH, MAX_HEIGHT, MAX_RGB_BYTES)


def validate_rgb_frame(*, width: int, height: int, pixels: bytes) -> None:
    """Validate a synthetic or already-acquired packed RGB24 frame, without copying it."""
    if type(width) is not int or type(height) is not int:
        raise ValueError("invalid frame dimensions")
    if not (1 <= width <= MAX_WIDTH and 1 <= height <= MAX_HEIGHT):
        raise ValueError("frame exceeds dimensions")
    if type(pixels) is not bytes or len(pixels) != width * height * 3:
        raise ValueError("invalid packed RGB frame")
