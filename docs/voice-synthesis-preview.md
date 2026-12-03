# Phase 9.4 — Piper synthesis preview

Local-only English preview using the approved Piper 1.8.0 installation and
`en_US-lessac-low` model in the ignored `.venv/piper-poc/models` directory.
The model is loaded only when invoked, using CPU. Input is bounded to 256
characters, with no control characters or raw phoneme overrides. Generated
chunks must be mono, signed 16-bit PCM at 16 kHz. Output is limited to 30
seconds and encoded using the existing canonical WAV codec. This limit bounds
retained audio, not the engine's internal allocation or inference duration.
Other voice models require a separate format assessment.

The CLI uses a fixed synthetic sentence, reports timing and audio length,
and optionally plays the audio synchronously from memory on Windows. It
writes no audio files, starts no server and does not persist text or audio.
The existing health-only service is unchanged. No production authorization,
timeout enforcement, process supervision or concurrency policy is provided.
Real user text must remain disabled until those controls are integrated.

From the Voice service directory, run the focused tests with Python 3.12:

```powershell
py -3.12 -B -m unittest discover -s tests -p test_synthesis.py -v
```

Subject to the existing 1536 MiB startup resource gate, run the synthetic
preview using the isolated Piper environment:

```powershell
.\.venv\piper-poc\Scripts\python.exe -B -m voice_processing.synthesis --play
```

The mocked engine tests do not establish real Piper synthesis, playback or
permanent-laptop capacity. Whisper and Piper should be run sequentially in
separate processes. Review Piper GPL and voice-specific licenses before
redistribution.
