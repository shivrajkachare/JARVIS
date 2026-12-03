"""Offline, bounded English Piper synthesis preview; no service route."""

from dataclasses import dataclass, field
from hashlib import file_digest
from pathlib import Path
from time import perf_counter
from typing import Iterable, Protocol
import argparse
import json
import sys
import unicodedata

from .audio import MAX_PCM_BYTES, SAMPLE_RATE, Pcm16Audio, encode_wav

MAX_TEXT_CHARS = 256
VOICE_NAME = "en_US-lessac-low.onnx"
VOICE_SHA256 = "f7d01dde371555732c4c314111ac79672b1a5ce2fc19266ab42178fd8df7f375"
SAMPLE_TEXT = "Hello. I am Jarvis. This is a local voice synthesis test."


class SynthesisError(ValueError):
    """Invalid or failed synthesis without exposing text or audio."""


class AudioChunk(Protocol):
    sample_rate: int
    sample_width: int
    sample_channels: int
    audio_int16_bytes: bytes


class SpeechEngine(Protocol):
    def synthesize(self, text: str) -> Iterable[AudioChunk]: ...


@dataclass(frozen=True, slots=True)
class SynthesizedAudio:
    wav: bytes = field(repr=False)
    duration_seconds: float


def validate_text(text: str) -> str:
    if (type(text) is not str or not 1 <= len(text) <= MAX_TEXT_CHARS
            or not text.strip() or any(unicodedata.category(c) in {"Cc", "Cf", "Cs"} for c in text)
            or "[[" in text or "]]" in text):
        raise SynthesisError("Invalid synthesis text")
    return text.strip()


def synthesize(engine: SpeechEngine, text: str) -> SynthesizedAudio:
    text = validate_text(text)
    pcm = bytearray()
    try:
        for chunk in engine.synthesize(text):
            if (chunk.sample_rate, chunk.sample_width, chunk.sample_channels) != (SAMPLE_RATE, 2, 1):
                raise SynthesisError("Unsupported synthesis audio format")
            data = chunk.audio_int16_bytes
            if type(data) is not bytes or not data or len(data) % 2:
                raise SynthesisError("Invalid synthesis frame")
            if len(data) > MAX_PCM_BYTES - len(pcm):
                raise SynthesisError("Synthesis audio limit exceeded")
            pcm.extend(data)
        if not pcm or not any(pcm):
            raise SynthesisError("Empty or silent synthesis audio")
        audio = Pcm16Audio(bytes(pcm))
        return SynthesizedAudio(encode_wav(audio), audio.duration_seconds)
    except SynthesisError:
        raise
    except Exception:
        raise SynthesisError("Speech synthesis failed") from None


def load_local_voice(model_dir: Path) -> SpeechEngine:
    model = model_dir / VOICE_NAME
    config = model_dir / (VOICE_NAME + ".json")
    try:
        if not model.is_file() or not config.is_file():
            raise SynthesisError("Local voice files missing")
        with model.open("rb") as stream:
            if file_digest(stream, "sha256").hexdigest() != VOICE_SHA256:
                raise SynthesisError("Local voice checksum mismatch")
        with config.open(encoding="utf-8") as stream:
            metadata = json.load(stream)
        if metadata["audio"]["sample_rate"] != SAMPLE_RATE or metadata["phoneme_type"] != "espeak":
            raise SynthesisError("Unsupported voice configuration")
        from piper import PiperVoice
        return PiperVoice.load(model, config_path=config, use_cuda=False)
    except SynthesisError:
        raise
    except Exception:
        raise SynthesisError("Local voice initialization failed") from None


def main() -> int:
    parser = argparse.ArgumentParser(description="Synthetic local Piper preview")
    parser.add_argument("--play", action="store_true", help="Play the synthetic sample on Windows")
    args = parser.parse_args()
    try:
        root = Path(__file__).resolve().parents[1] / ".venv" / "piper-poc" / "models"
        start = perf_counter()
        voice = load_local_voice(root)
        print(f"MODEL_LOAD_MS={round((perf_counter() - start) * 1000)}", flush=True)
        start = perf_counter()
        audio = synthesize(voice, SAMPLE_TEXT)
        print(f"SYNTHESIS_MS={round((perf_counter() - start) * 1000)}", flush=True)
        print(f"AUDIO_SECONDS={audio.duration_seconds:.3f} WAV_BYTES={len(audio.wav)}", flush=True)
        print("PIPER_SYNTHESIS=PASS", flush=True)
        if args.play:
            import winsound
            winsound.PlaySound(audio.wav, winsound.SND_MEMORY | winsound.SND_NODEFAULT)
            print("PIPER_PLAYBACK=COMPLETE", flush=True)
        return 0
    except SynthesisError as error:
        print(str(error), file=sys.stderr)
        return 1
    except Exception:
        print("Local playback failed", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
