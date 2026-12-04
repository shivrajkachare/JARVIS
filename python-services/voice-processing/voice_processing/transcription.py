"""Unbound local Whisper transcription. No HTTP, database or Kafka integration."""

import argparse
import json
import os
import re
from dataclasses import dataclass, field
from pathlib import Path
from time import perf_counter

from .audio import MAX_WAV_BYTES, Pcm16Audio, decode_wav

MAX_TRANSCRIPT_BYTES = 8192
MAX_SEGMENTS = 128
_LANGUAGES = {"auto", "en", "hi", "mr"}
_MODEL_FILES = ("config.json", "model.bin", "tokenizer.json", "vocabulary.txt")


class TranscriptionError(RuntimeError):
    """Safe failure without including audio, transcript or engine exception text."""


@dataclass(frozen=True, slots=True)
class Transcript:
    text: str = field(repr=False)
    language: str
    duration_seconds: float


def transcribe_wav(payload: bytes, model, language: str = "auto") -> Transcript:
    """Validate canonical WAV and exhaust the engine's lazy segment stream."""
    audio = decode_wav(payload)
    if not isinstance(language, str) or language not in _LANGUAGES:
        raise TranscriptionError("Unsupported language selection")
    if not any(audio.samples):
        return Transcript("", language if language != "auto" else "und", audio.duration_seconds)
    pieces = []
    size = 0
    try:
        segments, info = model.transcribe(
            audio, language=None if language == "auto" else language,
            task="transcribe", beam_size=1, temperature=0.0,
            condition_on_previous_text=False, vad_filter=False,
            max_new_tokens=128, word_timestamps=False,
        )
        detected = info.language
        if (not isinstance(detected, str) or not re.fullmatch(r"[a-z]{2,3}", detected)
                or (language != "auto" and detected != language)):
            raise TranscriptionError("Invalid recognition language")
        for index, segment in enumerate(segments):
            if index >= MAX_SEGMENTS:
                raise TranscriptionError("Too many transcription segments")
            if not isinstance(segment.text, str) or "\0" in segment.text:
                raise TranscriptionError("Invalid transcription output")
            text = segment.text.strip()
            if text:
                size += len(text.encode("utf-8")) + bool(pieces)
                if size > MAX_TRANSCRIPT_BYTES:
                    raise TranscriptionError("Transcript exceeds size limit")
                pieces.append(text)
    except TranscriptionError:
        raise
    except Exception:
        raise TranscriptionError("Local recognition failed") from None
    return Transcript(" ".join(pieces), detected, audio.duration_seconds)


class _LocalWhisper:
    def __init__(self, model):
        self.model = model

    def transcribe(self, audio: Pcm16Audio, **options):
        # Whisper accepts normalized mono 16 kHz samples directly.
        import numpy as np
        waveform = np.frombuffer(audio.samples, dtype="<i2").astype(np.float32)
        waveform /= 32768
        return self.model.transcribe(waveform, **options)


def load_local_model(model_path: Path):
    """Load only an existing local model, with no fallback model download."""
    root = model_path.resolve()
    if not root.is_dir() or any(not (root / name).is_file() or (root / name).stat().st_size == 0
                                for name in _MODEL_FILES):
        raise TranscriptionError("Local Whisper model files are incomplete")
    os.environ["HF_HUB_OFFLINE"] = "1"
    os.environ["HF_HUB_DISABLE_TELEMETRY"] = "1"
    os.environ["HF_HUB_DISABLE_IMPLICIT_TOKEN"] = "1"
    try:
        from faster_whisper import WhisperModel
        model = WhisperModel(str(root), device="cpu", compute_type="int8", cpu_threads=2,
                             num_workers=1, local_files_only=True)
        return _LocalWhisper(model)
    except Exception:
        raise TranscriptionError("Local model loading failed") from None


def read_wav(path: Path) -> bytes:
    if not path.is_file():
        raise TranscriptionError("Audio file unavailable")
    with path.open("rb") as stream:
        return stream.read(MAX_WAV_BYTES + 1)


def main() -> int:
    parser = argparse.ArgumentParser(description="Offline local WAV recognition preview")
    parser.add_argument("wav", type=Path)
    parser.add_argument("--language", choices=sorted(_LANGUAGES), default="auto")
    parser.add_argument("--show-text", action="store_true", help="Explicitly print transcript locally")
    args = parser.parse_args()
    try:
        payload = read_wav(args.wav)
        decode_wav(payload)  # Reject invalid input before loading the model.
        root = Path(__file__).resolve().parents[1] / ".venv" / "whisper-poc" / "models" / "tiny"
        start = perf_counter()
        model = load_local_model(root)
        load_ms = round((perf_counter() - start) * 1000)
        start = perf_counter()
        result = transcribe_wav(payload, model, args.language)
        elapsed_ms = round((perf_counter() - start) * 1000)
    except Exception:
        print("WHISPER_TRANSCRIPTION=FAILED")
        return 1
    print(f"AUDIO_SECONDS={result.duration_seconds:.3f} LANGUAGE={result.language}")
    print(f"MODEL_LOAD_MS={load_ms} INFERENCE_MS={elapsed_ms}")
    if args.show_text:
        print("TRANSCRIPT=" + json.dumps(result.text, ensure_ascii=True))
    if not result.text:
        print("WHISPER_TRANSCRIPTION=NO_SPEECH")
        return 2
    print("WHISPER_TRANSCRIPTION=COMPLETE")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
