# Phase 9.3 — Local Whisper transcription preview

An unbound adapter accepts only the Phase 9.1 canonical bounded WAV format,
loads the already provisioned multilingual Tiny model in the isolated
`.venv/whisper-poc` environment, and uses local CPU INT8 with two threads and
one worker. The model files are required locally; Hugging Face offline mode
is set before import. The preview supports English, Hindi, Marathi and
automatic language detection. Output is untrusted text, not an action or
an authorization. Silent zero PCM is handled without recognition; this is
not a general voice activity detector. Tiny model accuracy is unverified.

From `python-services/voice-processing` in PowerShell:

```powershell
py -3.12 -B -m unittest discover -s tests -p test_transcription.py -v
.\.venv\whisper-poc\Scripts\python.exe -B -m voice_processing.transcription 'C:\path\to\synthetic.wav' --language en --show-text
```

The opt-in `--show-text` prints the transcript in the local console; omit it
for private material. Nothing is sent to a provider or written by the
adapter. Exit 0 denotes a nonempty result, 2 denotes no recognized text, and
1 denotes failure. A nonempty output is not proof of recognition accuracy.
The CLI prints model load and inference times, not peak resource usage.
The preview is serial and does not enforce a hard inference timeout. A
protected service must add admission, a bounded worker/deadline and cleanup,
trusted peer authorization, fresh scope and disclosure checks before use.
No routes are installed; no changes are made to the health-only service.
Permanent-target performance, real microphone transcription, language
quality, and end-to-end Java integration remain separate requirements.
