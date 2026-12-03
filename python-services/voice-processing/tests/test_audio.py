import io
import struct
import unittest
import wave

from voice_processing.audio import (
    AudioFormatError, MAX_PCM_BYTES, MAX_SECONDS, MAX_WAV_BYTES,
    Pcm16Audio, SAMPLE_RATE, decode_wav, encode_wav,
)


class AudioTests(unittest.TestCase):
    def setUp(self):
        self.samples = struct.pack("<hhh", -32768, 0, 32767)
        self.wav = encode_wav(Pcm16Audio(self.samples))

    def changed(self, offset, value, fmt="<I"):
        payload = bytearray(self.wav)
        struct.pack_into(fmt, payload, offset, value)
        return bytes(payload)

    def test_round_trip_and_metadata(self):
        audio = decode_wav(self.wav)
        self.assertEqual(audio.samples, self.samples)
        self.assertEqual(audio.frame_count, 3)
        self.assertEqual(audio.duration_seconds, 3 / SAMPLE_RATE)
        self.assertNotIn(repr(self.samples), repr(audio))

    def test_standard_wave_reader_accepts_encoder(self):
        with wave.open(io.BytesIO(self.wav), "rb") as reader:
            self.assertEqual(reader.getparams()[:4], (1, 2, SAMPLE_RATE, 3))
            self.assertEqual(reader.readframes(3), self.samples)

    def test_standard_wave_writer_accepted(self):
        output = io.BytesIO()
        with wave.open(output, "wb") as writer:
            writer.setnchannels(1)
            writer.setsampwidth(2)
            writer.setframerate(SAMPLE_RATE)
            writer.writeframes(self.samples)
        self.assertEqual(decode_wav(output.getvalue()).samples, self.samples)

    def test_exact_duration_limit(self):
        audio = Pcm16Audio(b"\0" * MAX_PCM_BYTES)
        payload = encode_wav(audio)
        self.assertEqual(len(payload), MAX_WAV_BYTES)
        self.assertEqual(decode_wav(payload).duration_seconds, MAX_SECONDS)
        with self.assertRaises(AudioFormatError):
            Pcm16Audio(audio.samples + b"\0\0")
        with self.assertRaises(AudioFormatError):
            decode_wav(payload + b"\0\0")

    def test_minimum_complete_frame(self):
        self.assertEqual(decode_wav(encode_wav(Pcm16Audio(b"\0\0"))).frame_count, 1)

    def test_invalid_pcm(self):
        for value in (None, "audio", bytearray(2), b"", b"\0", b"\0" * 3):
            with self.subTest(kind=type(value).__name__), self.assertRaises(AudioFormatError):
                Pcm16Audio(value)
        with self.assertRaises(AudioFormatError):
            encode_wav(self.samples)

    def test_truncated_and_trailing_data(self):
        for payload in (b"", self.wav[:43], self.wav[:-1], self.wav + b"\0\0", bytearray(self.wav)):
            with self.subTest(length=len(payload)), self.assertRaises(AudioFormatError):
                decode_wav(payload)

    def test_incorrect_container_markers(self):
        for offset in (0, 8, 12, 36):
            with self.subTest(offset=offset), self.assertRaises(AudioFormatError):
                decode_wav(self.changed(offset, b"JUNK", "<4s"))

    def test_invalid_declared_lengths(self):
        for offset, value in ((4, 0), (4, 2**32 - 1), (40, 0), (40, 2**32 - 1)):
            with self.subTest(offset=offset, value=value), self.assertRaises(AudioFormatError):
                decode_wav(self.changed(offset, value))

    def test_unsupported_format_fields(self):
        for offset, value, fmt in ((16, 18, "<I"), (20, 3, "<H"), (22, 2, "<H"),
                                   (24, 48000, "<I"), (28, 1, "<I"), (32, 4, "<H"),
                                   (34, 24, "<H")):
            with self.subTest(offset=offset), self.assertRaises(AudioFormatError):
                decode_wav(self.changed(offset, value, fmt))

    def test_odd_frame_even_with_matching_lengths(self):
        payload = bytearray(self.wav[:-1])
        struct.pack_into("<I", payload, 4, len(payload) - 8)
        struct.pack_into("<I", payload, 40, len(payload) - 44)
        with self.assertRaises(AudioFormatError):
            decode_wav(bytes(payload))

    def test_reject_extra_chunks_even_with_matching_riff_length(self):
        payload = bytearray(self.wav[:36] + b"JUNK\x02\0\0\0\0\0" + self.wav[36:])
        struct.pack_into("<I", payload, 4, len(payload) - 8)
        with self.assertRaises(AudioFormatError):
            decode_wav(bytes(payload))


if __name__ == "__main__":
    unittest.main()
