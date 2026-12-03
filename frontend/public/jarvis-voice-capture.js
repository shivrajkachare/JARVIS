/* global AudioWorkletProcessor, registerProcessor, sampleRate */
// The microphone is never routed to the speakers: outputs are left silent.
class JarvisVoiceCapture extends AudioWorkletProcessor {
  constructor() {
    super();
    this.samples = new Float32Array(480000);
    this.count = 0;
    this.finished = false;
    this.port.onmessage = event => {
      if (event.data === "stop") this.finish();
    };
  }
  finish() {
    if (this.finished) return;
    this.finished = true;
    const result = this.samples.slice(0, this.count);
    this.samples = new Float32Array(0);
    this.port.postMessage(result.buffer, [result.buffer]);
  }
  process(inputs) {
    if (this.finished) return false;
    if (sampleRate !== 16000) {
      this.finish();
      return false;
    }
    const channel = inputs[0]?.[0];
    if (channel) {
      const take = Math.min(channel.length, this.samples.length - this.count);
      this.samples.set(channel.subarray(0, take), this.count);
      this.count += take;
      if (this.count === this.samples.length) this.finish();
    }
    return !this.finished;
  }
}
registerProcessor("jarvis-voice-capture", JarvisVoiceCapture);
