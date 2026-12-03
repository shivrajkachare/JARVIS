import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { runInNewContext } from "node:vm";
import { encodeVoiceWav, MAX_FRAMES } from "../src/lib/voice-wav.mjs";

test("canonical PCM WAV fields and signed samples", () => {
  const data = Buffer.from(encodeVoiceWav(new Float32Array([-1, 0, 1])));
  assert.equal(data.length, 50);
  assert.equal(data.toString("ascii", 0, 4), "RIFF");
  assert.equal(data.readUInt32LE(4), 42);
  assert.equal(data.toString("ascii", 8, 16), "WAVEfmt ");
  assert.equal(data.readUInt32LE(16), 16);
  assert.equal(data.readUInt16LE(20), 1);
  assert.equal(data.readUInt16LE(22), 1);
  assert.equal(data.readUInt32LE(24), 16000);
  assert.equal(data.readUInt32LE(28), 32000);
  assert.equal(data.readUInt16LE(32), 2);
  assert.equal(data.readUInt16LE(34), 16);
  assert.equal(data.toString("ascii", 36, 40), "data");
  assert.equal(data.readUInt32LE(40), 6);
  assert.deepEqual([44, 46, 48].map(offset => data.readInt16LE(offset)), [-32768, 0, 32767]);
});
test("maximum length, invalid lengths and nonfinite samples", () => {
  assert.equal(encodeVoiceWav(new Float32Array(MAX_FRAMES)).byteLength, 960044);
  for (const invalid of [null, [], new Float32Array(0), new Float32Array(MAX_FRAMES + 1), new Float32Array([NaN])]) {
    assert.throws(() => encodeVoiceWav(invalid));
  }
});
function worklet(rate = 16000) {
  let Processor;
  class Base {
    constructor() { this.port = { postMessage: data => this.output.push(data) }; this.output = []; }
  }
  runInNewContext(readFileSync(new URL("../public/jarvis-voice-capture.js", import.meta.url), "utf8"), {
    AudioWorkletProcessor: Base, sampleRate: rate, Float32Array,
    registerProcessor: (_name, type) => { Processor = type; },
  });
  return new Processor();
}
test("worklet stop sends exact captured frames only once", () => {
  const node = worklet();
  assert.equal(node.process([[new Float32Array([1, 0, -1])]]), true);
  node.port.onmessage({ data: "stop" });
  node.port.onmessage({ data: "stop" });
  assert.equal(node.process([[new Float32Array(1)]]), false);
  assert.equal(node.output.length, 1);
  assert.deepEqual([...new Float32Array(node.output[0])], [1, 0, -1]);
});
test("worklet cap and incorrect sample rate", () => {
  const node = worklet();
  assert.equal(node.process([[new Float32Array(MAX_FRAMES + 1)]]), false);
  assert.equal(node.output[0].byteLength, MAX_FRAMES * 4);
  const wrong = worklet(48000);
  assert.equal(wrong.process([[new Float32Array(10)]]), false);
  assert.equal(wrong.output[0].byteLength, 0);
});
