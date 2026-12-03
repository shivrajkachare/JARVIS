import { encodeVoiceWav, SAMPLE_RATE } from "./voice-wav.mjs";

export type Capture = { stop: () => void; cancel: () => void };
type Callbacks = { ready: () => void; result: (wav: Blob) => void; failed: () => void };

// One capture per user action; no fetch/upload and no persistent storage.
export function captureVoice(callbacks: Callbacks): Capture {
  let ended = false;
  let stopping = false;
  let stream: MediaStream | undefined;
  let context: AudioContext | undefined;
  let node: AudioWorkletNode | undefined;
  let input: MediaStreamAudioSourceNode | undefined;
  let timer: number | undefined;

  function release() {
    if (timer !== undefined) window.clearTimeout(timer);
    document.removeEventListener("visibilitychange", visibility);
    // Release microphone access before optional graph cleanup.
    stream?.getTracks().forEach(track => track.stop());
    if (node) {
      node.port.onmessage = null;
      node.onprocessorerror = null;
      node.port.close();
      node.disconnect();
    }
    input?.disconnect();
    if (context && context.state !== "closed") void context.close().catch(() => {});
  }
  function finish(wav?: Blob, report = true) {
    if (ended) return;
    ended = true;
    release();
    if (report) {
      if (wav) callbacks.result(wav);
      else callbacks.failed();
    }
  }
  function visibility() {
    if (document.hidden) finish();
  }
  function stop() {
    if (ended || stopping) return;
    if (!node) { finish(); return; }
    stopping = true;
    if (timer !== undefined) window.clearTimeout(timer);
    // Request the final samples and bound the wait for an unresponsive worklet.
    timer = window.setTimeout(() => finish(), 2000);
    node.port.postMessage("stop");
  }
  async function start() {
    try {
      if (!window.isSecureContext || !navigator.mediaDevices?.getUserMedia || document.hidden) {
        finish(); return;
      }
      document.addEventListener("visibilitychange", visibility);
      timer = window.setTimeout(() => finish(), 15000);
      // Construct/resume in the click's execution path, before asking for permission.
      context = new AudioContext({ sampleRate: SAMPLE_RATE });
      const resume = context.resume();
      // Attach rejection handling immediately, even while awaiting permission.
      void resume.catch(() => finish());
      const acquired = await navigator.mediaDevices.getUserMedia({ audio: { channelCount: 1 }, video: false });
      if (ended) { acquired.getTracks().forEach(track => track.stop()); return; }
      stream = acquired;
      await resume;
      if (ended) return;
      if (context.sampleRate !== SAMPLE_RATE || context.state !== "running") { finish(); return; }
      await context.audioWorklet.addModule("/jarvis-voice-capture.js");
      if (ended) return;
      input = context.createMediaStreamSource(stream);
      node = new AudioWorkletNode(context, "jarvis-voice-capture", {
        channelCount: 1, channelCountMode: "explicit", numberOfInputs: 1,
        numberOfOutputs: 1, outputChannelCount: [1],
      });
      node.onprocessorerror = () => finish();
      node.port.onmessage = event => {
        if (ended) return;
        try {
          if (!(event.data instanceof ArrayBuffer)) throw new Error("Invalid audio");
          finish(new Blob([encodeVoiceWav(new Float32Array(event.data))], { type: "audio/wav" }));
        } catch { finish(); }
      };
      stream.getAudioTracks().forEach(track => track.addEventListener("ended", () => finish(), { once: true }));
      if (!stream.getAudioTracks().some(track => track.readyState === "live")) { finish(); return; }
      input.connect(node);
      node.connect(context.destination);
      if (timer !== undefined) window.clearTimeout(timer);
      timer = window.setTimeout(stop, 30000);
      callbacks.ready();
    } catch { finish(); }
  }
  void start();
  return { stop, cancel: () => finish(undefined, false) };
}
