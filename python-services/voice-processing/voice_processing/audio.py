"""Bounded, canonical WAV input for the future transcription path."""

from dataclasses import dataclass, field
from struct import Struct

SAMPLE_RATE = 16_000
CHANNELS = 1
BITS_PER_SAMPLE = 16
FRAME_BYTES = CHANNELS * BITS_PER_SAMPLE // 8
MAX_SECONDS = 30
MAX_PCM_BYTES = SAMPLE_RATE * FRAME_BYTES * MAX_SECONDS
_HEADER = Struct("<4sI4s4sIHHIIHH4sI")
MAX_WAV_BYTES = _HEADER.size + MAX_PCM_BYTES


class AudioFormatError(ValueError):
    """Invalid or unsupported audio, without including the audio in errors."""


def _validate_pcm(samples: bytes) -> None:
    if (type(samples) is not bytes or not FRAME_BYTES <= len(samples) <= MAX_PCM_BYTES
            or len(samples) % FRAME_BYTES):
        raise AudioFormatError("Invalid PCM size")


@dataclass(frozen=True, slots=True)
class Pcm16Audio:
    """Immutable mono 16 kHz signed little-endian PCM, at most 30 seconds."""

    samples: bytes = field(repr=False)

    def __post_init__(self) -> None:
        _validate_pcm(self.samples)

    @property
    def frame_count(self) -> int:
        return len(self.samples) // FRAME_BYTES

    @property
    def duration_seconds(self) -> float:
        return self.frame_count / SAMPLE_RATE


def encode_wav(audio: Pcm16Audio) -> bytes:
    """Encode the exact canonical format accepted by decode_wav."""
    if type(audio) is not Pcm16Audio:
        raise AudioFormatError("Invalid PCM audio")
    samples = audio.samples
    _validate_pcm(samples)
    return _HEADER.pack(
        b"RIFF", _HEADER.size - 8 + len(samples), b"WAVE", b"fmt ", 16,
        1, CHANNELS, SAMPLE_RATE, SAMPLE_RATE * FRAME_BYTES, FRAME_BYTES,
        BITS_PER_SAMPLE, b"data", len(samples),
    ) + samples


def decode_wav(payload: bytes) -> Pcm16Audio:
    """Accept only a complete canonical PCM WAV; reject other WAV variants."""
    if (type(payload) is not bytes or
            not _HEADER.size + FRAME_BYTES <= len(payload) <= MAX_WAV_BYTES):
        raise AudioFormatError("Invalid WAV size")
    (riff, riff_size, wave, fmt, fmt_size, encoding, channels, rate,
     byte_rate, alignment, bits, data, data_size) = _HEADER.unpack_from(payload)
    if (riff, wave, fmt, data) != (b"RIFF", b"WAVE", b"fmt ", b"data"):
        raise AudioFormatError("Unsupported WAV layout")
    if (fmt_size, encoding, channels, rate, byte_rate, alignment, bits) != (
            16, 1, CHANNELS, SAMPLE_RATE, SAMPLE_RATE * FRAME_BYTES,
            FRAME_BYTES, BITS_PER_SAMPLE):
        raise AudioFormatError("Unsupported WAV format")
    if riff_size != len(payload) - 8 or data_size != len(payload) - _HEADER.size:
        raise AudioFormatError("Invalid WAV lengths")
    if data_size % FRAME_BYTES:
        raise AudioFormatError("Incomplete PCM frame")
    return Pcm16Audio(payload[_HEADER.size:])
