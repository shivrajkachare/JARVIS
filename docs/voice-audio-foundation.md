# Phase 9.1 — Voice audio foundation

The unbound Python audio module defines a proposed, intentionally narrow
transcription input format: canonical RIFF/WAVE, PCM signed 16-bit little-endian,
mono, 16,000 samples/s, one complete frame through 30 seconds inclusive.
The maximum payload is 960,044 bytes (44-byte header and 960,000 PCM bytes).
The decoder validates the exact header, format and lengths before extracting
samples. Extra chunks, other WAV variants, compressed audio, empty audio and
partial frames are rejected. This is not a general-purpose WAV reader.

The browser capture implementation must explicitly normalize audio to this
format; typical MediaRecorder WebM/Opus output is not accepted. Browser input
rates and channels must be measured rather than assumed. Piper synthesis
output may have a different rate and needs a separate output contract.

Audio is processed in memory, with no model, file writes, network, database or
Kafka operations. No production route is installed. A future authenticated
transport must enforce the byte limit during request streaming, verify scope
before processing, bound concurrent work and deadlines, and preserve the
existing text fallback. Raw audio must not enter logs or Kafka. Model
installation, license and performance verification, actual capture and
protected service integration remain separate checkpoints.

Focused standard-library validation (from the Voice service directory):

```powershell
py -3.12 -B -m unittest discover -s tests -p test_audio.py -v
```

Passing this suite verifies the codec contract, not real recording, speech
recognition, synthesis, authorization, or permanent-laptop performance.
