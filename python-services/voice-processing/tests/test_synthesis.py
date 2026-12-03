from pathlib import Path
from tempfile import TemporaryDirectory
from types import SimpleNamespace
import unittest

from voice_processing.audio import MAX_PCM_BYTES, decode_wav
from voice_processing.synthesis import (
    MAX_TEXT_CHARS, SynthesisError, VOICE_NAME, load_local_voice, synthesize,
)


def chunk(data=b"\x01\x00", **overrides):
    return SimpleNamespace(**({"sample_rate": 16000, "sample_width": 2,
                               "sample_channels": 1, "audio_int16_bytes": data} | overrides))


class Engine:
    def __init__(self, *chunks):
        self.chunks = chunks
        self.calls = []

    def synthesize(self, text):
        self.calls.append(text)
        yield from self.chunks


class SynthesisTests(unittest.TestCase):
    def test_chunks_encode_canonical_wav(self):
        engine = Engine(chunk(), chunk(b"\x00\x80"))
        result = synthesize(engine, " Test ")
        self.assertEqual(engine.calls, ["Test"])
        self.assertEqual(decode_wav(result.wav).samples, b"\x01\x00\x00\x80")
        self.assertEqual(result.duration_seconds, 2 / 16000)

    def test_invalid_text_never_calls_engine(self):
        for text in (None, "", " ", "a" * (MAX_TEXT_CHARS + 1), "a\0", "a\n", "a\u200b", "a\ud800", "[[test]]"):
            engine = Engine(chunk())
            with self.subTest(kind=type(text).__name__), self.assertRaises(SynthesisError):
                synthesize(engine, text)
            self.assertEqual(engine.calls, [])

    def test_text_limit(self):
        synthesize(Engine(chunk()), "a" * MAX_TEXT_CHARS)

    def test_format_rejected(self):
        for field, value in (("sample_rate", 22050), ("sample_width", 4), ("sample_channels", 2)):
            with self.subTest(field=field), self.assertRaises(SynthesisError):
                synthesize(Engine(chunk(**{field: value})), "Test")

    def test_bad_chunk(self):
        for data in (b"", b"\x01", bytearray(2), None):
            with self.subTest(kind=type(data).__name__), self.assertRaises(SynthesisError):
                synthesize(Engine(chunk(data)), "Test")

    def test_empty_and_silent_output(self):
        for engine in (Engine(), Engine(chunk(b"\0\0"))):
            with self.assertRaises(SynthesisError):
                synthesize(engine, "Test")

    def test_output_limit(self):
        full = chunk(b"\x01\x00" * (MAX_PCM_BYTES // 2))
        self.assertEqual(synthesize(Engine(full), "Test").duration_seconds, 30)
        with self.assertRaises(SynthesisError):
            synthesize(Engine(full, chunk()), "Test")

    def test_lazy_engine_failure_redacted(self):
        class Failing:
            def synthesize(self, text):
                yield chunk()
                raise RuntimeError("private text")
        with self.assertRaisesRegex(SynthesisError, "^Speech synthesis failed$"):
            synthesize(Failing(), "Test")

    def test_missing_and_bad_model(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaisesRegex(SynthesisError, "missing"):
                load_local_voice(root)
            (root / VOICE_NAME).write_bytes(b"not the model")
            (root / (VOICE_NAME + ".json")).write_text("{}", encoding="utf-8")
            with self.assertRaisesRegex(SynthesisError, "checksum mismatch"):
                load_local_voice(root)


if __name__ == "__main__":
    unittest.main()
