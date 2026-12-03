"use client";

import { useCallback, useEffect, useRef, useState, useReducer } from "react";
import { captureVoice, type Capture } from "@/lib/voice-capture";

import { advanceVoicePreview, SAMPLE_TRANSCRIPT, SAMPLE_REPLY, type PreviewStage } from "@/lib/voice-turn-preview.mjs";

type State = "idle" | "starting" | "recording" | "stopping" | "ready" | "error";

export default function VoicePreview() {
  const [state, setState] = useState<State>("idle");
  const [url, setUrl] = useState("");
  const [stage, advance] = useReducer(advanceVoicePreview, "idle" as PreviewStage);
  const capture = useRef<Capture | null>(null);
  const playback = useRef("");

  const discard = useCallback(() => {
    capture.current?.cancel();
    capture.current = null;
    if (playback.current) URL.revokeObjectURL(playback.current);
    playback.current = "";
  }, []);
  useEffect(() => () => { discard(); }, [discard]);

  const start = useCallback(() => {
    discard();
    setUrl("");
    advance("reset");
    setState("starting");
    capture.current = captureVoice({
      ready: () => setState("recording"),
      result: wav => {
        const next = URL.createObjectURL(wav);
        playback.current = next;
        setUrl(next);
        setState("ready");
      },
      failed: () => setState("error"),
    });
  }, [discard]);
  const stop = useCallback(() => { setState("stopping"); capture.current?.stop(); }, []);
  const cancel = useCallback(() => { discard(); setUrl(""); advance("reset"); setState("idle"); }, [discard]);
  const busy = state === "starting" || state === "recording" || state === "stopping";

  return <main className="feature-page">
    <header className="feature-heading"><h1>Voice preview</h1><span className="mode-pill mode-fixture">LOCAL ONLY</span></header>
    <p className="feature-intro">Use a short synthetic test phrase. Audio stays in this tab and is never sent to a service. Recording stops at 30 seconds or when the tab is hidden. The workflow below uses fixed simulated text and prerecorded synthetic speech, not actual Whisper, Chat or Piper processing.</p>
    <div className="task-filters">
      <button type="button" onClick={start} disabled={busy}>Start recording</button>
      <button type="button" onClick={stop} disabled={state !== "recording"}>Stop recording</button>
      <button type="button" onClick={cancel} disabled={state === "idle"}>Discard recording</button>
    </div>
    <p role="status" className="task-feedback">{state === "starting" ? "Allow microphone access in your browser." :
      state === "recording" ? "Recording - speak now." : state === "stopping" ? "Finishing recording..." :
      state === "ready" ? "Recording ready for local playback." : state === "error" ? "Recording unavailable. Check microphone permission and keep this tab visible." : "Ready to record."}</p>
    {url && <audio controls src={url} aria-label="Recorded audio preview" />}
    {state === "ready" && url && <section aria-label="Simulated voice workflow">
      <h2>Voice workflow — simulation only</h2>
      <p>Your recording is not analyzed. The transcript and reply are fixed samples.</p>
      <button type="button" onClick={() => advance("transcribe")} disabled={stage !== "idle"}>Simulate transcription</button>
      {stage !== "idle" && <>
        <p><strong>Sample transcript:</strong> {SAMPLE_TRANSCRIPT}</p>
        <button type="button" onClick={() => advance("send")} disabled={stage !== "transcribed"}>Simulate chat response</button>
      </>}
      {(stage === "answered" || stage === "audio") && <>
        <p><strong>Sample response:</strong> {SAMPLE_REPLY}</p>
        <button type="button" onClick={() => advance("speak")} disabled={stage !== "answered"}>Prepare sample audio</button>
      </>}
      {stage === "audio" && <>
        <p>Prerecorded synthetic audio (not Piper). Play to preview the response.</p>
        <audio controls preload="none" src="/jarvis-voice-fixture.wav" aria-label="Simulated response audio" />
      </>}
    </section>}
  </main>;
}
