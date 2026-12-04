import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import Mock

from voice_processing.audio import AudioFormatError, Pcm16Audio, encode_wav, MAX_WAV_BYTES
from voice_processing.transcription import (
    MAX_SEGMENTS, MAX_TRANSCRIPT_BYTES, TranscriptionError, load_local_model,
    read_wav, transcribe_wav,
)


class TranscriptionTests(unittest.TestCase):
    def setUp(self):
        self.wav = encode_wav(Pcm16Audio(b"\x01\x00" * 16000))
        self.model = Mock()

    def reply(self, texts, language="en"):
        self.model.transcribe.return_value = (
            (SimpleNamespace(text=text) for text in texts), SimpleNamespace(language=language))

    def test_lazy_segments_and_options(self):
        def segments(audio, **options):
            self.assertEqual(options["beam_size"], 1)
            self.assertEqual(options["task"], "transcribe")
            self.assertEqual(options["language"], "en")
            self.assertFalse(options["condition_on_previous_text"])
            self.assertFalse(options["vad_filter"])
            def lazy():
                self.assertEqual(encode_wav(audio), self.wav)
                yield SimpleNamespace(text=" Hello ")
                yield SimpleNamespace(text=" test. ")
            return lazy(), SimpleNamespace(language="en")
        self.model.transcribe.side_effect = segments
        result = transcribe_wav(self.wav, self.model, "en")
        self.assertEqual((result.text, result.language, result.duration_seconds), ("Hello test.", "en", 1))
        self.assertNotIn(result.text, repr(result))

    def test_auto_language(self):
        self.reply(["नमस्कार"], "mr")
        self.assertEqual(transcribe_wav(self.wav, self.model).language, "mr")
        self.assertIsNone(self.model.transcribe.call_args.kwargs["language"])

    def test_invalid_audio_and_language_rejected_before_engine(self):
        with self.assertRaises(AudioFormatError):
            transcribe_wav(b"bad", self.model)
        for language in ("xx", None, []):
            with self.assertRaises(TranscriptionError):
                transcribe_wav(self.wav, self.model, language)
        self.model.transcribe.assert_not_called()

    def test_digital_silence(self):
        result = transcribe_wav(encode_wav(Pcm16Audio(b"\0\0")), self.model)
        self.assertEqual((result.text, result.language), ("", "und"))
        self.model.transcribe.assert_not_called()

    def test_empty_segments(self):
        self.reply([" ", ""])
        self.assertEqual(transcribe_wav(self.wav, self.model).text, "")

    def test_invalid_result(self):
        for texts, language in (([None], "en"), (["x\0"], "en"), (["x"], "bad!"), (["x"], "hi")):
            self.reply(texts, language)
            with self.assertRaises(TranscriptionError):
                transcribe_wav(self.wav, self.model, "en")

    def test_limits(self):
        self.reply(["é" * (MAX_TRANSCRIPT_BYTES // 2)])
        self.assertEqual(len(transcribe_wav(self.wav, self.model).text.encode()), MAX_TRANSCRIPT_BYTES)
        for texts in (["é" * (MAX_TRANSCRIPT_BYTES // 2 + 1)], [""] * (MAX_SEGMENTS + 1)):
            self.reply(texts)
            with self.assertRaises(TranscriptionError):
                transcribe_wav(self.wav, self.model)

    def test_lazy_failure_redacted(self):
        def broken():
            yield SimpleNamespace(text="hello")
            raise RuntimeError("private text")
        self.model.transcribe.return_value = broken(), SimpleNamespace(language="en")
        with self.assertRaisesRegex(TranscriptionError, "^Local recognition failed$"):
            transcribe_wav(self.wav, self.model)

    def test_missing_model_and_bounded_file_read(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            with self.assertRaises(TranscriptionError):
                load_local_model(root)
            path = root / "audio.wav"
            path.write_bytes(b"x" * (MAX_WAV_BYTES + 100))
            self.assertEqual(len(read_wav(path)), MAX_WAV_BYTES + 1)
            with self.assertRaises(TranscriptionError):
                read_wav(root / "missing.wav")


if __name__ == "__main__":
    unittest.main()
