"""Run explicitly in the provisioned Whisper environment, which supplies NumPy."""
import struct
import unittest
from types import SimpleNamespace
from unittest.mock import Mock

import numpy as np

from voice_processing.audio import Pcm16Audio, encode_wav
from voice_processing.transcription import _LocalWhisper, transcribe_wav


class WhisperWaveformTests(unittest.TestCase):
    def test_engine_receives_normalized_mono_samples(self):
        engine = Mock()
        engine.transcribe.return_value = ([SimpleNamespace(text="sample")], SimpleNamespace(language="en"))
        wav = encode_wav(Pcm16Audio(struct.pack("<5h", -32768, -1, 0, 1, 32767)))
        result = transcribe_wav(wav, _LocalWhisper(engine), "en")
        samples, = engine.transcribe.call_args.args
        self.assertEqual(samples.dtype, np.float32)
        np.testing.assert_array_equal(samples, [-1, -1 / 32768, 0, 1 / 32768, 32767 / 32768])
        self.assertEqual(result.text, "sample")
