import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { advanceVoicePreview, SAMPLE_REPLY, SAMPLE_TRANSCRIPT } from "../src/lib/voice-turn-preview.mjs";

test("ordered fixture workflow", () => {
  let stage = "idle";
  for (const [action, expected] of [["transcribe", "transcribed"], ["send", "answered"], ["speak", "audio"], ["reset", "idle"]]) {
    stage = advanceVoicePreview(stage, action);
    assert.equal(stage, expected);
  }
});
test("out of order and repeated actions do not advance", () => {
  for (const [stage, action] of [["idle", "send"], ["idle", "speak"], ["transcribed", "transcribe"], ["transcribed", "speak"], ["answered", "send"], ["audio", "speak"]]) {
    assert.equal(advanceVoicePreview(stage, action), stage);
  }
});
test("discard resets every stage", () => {
  for (const stage of ["idle", "transcribed", "answered", "audio"]) assert.equal(advanceVoicePreview(stage, "reset"), "idle");
});
test("fixture response audio has expected PCM format", () => {
  assert.ok(SAMPLE_TRANSCRIPT.length > 0 && SAMPLE_REPLY.length > 0);
  const wav = readFileSync(new URL("../public/jarvis-voice-fixture.wav", import.meta.url));
  assert.equal(wav.toString("ascii", 0, 4), "RIFF");
  assert.equal(wav.toString("ascii", 8, 12), "WAVE");
  assert.equal(wav.readUInt16LE(20), 1);
  assert.equal(wav.readUInt16LE(22), 1);
  assert.equal(wav.readUInt32LE(24), 16000);
  assert.equal(wav.readUInt16LE(34), 16);
  assert.equal(wav.toString("ascii", 36, 40), "data");
  assert.equal(wav.readUInt32LE(40), wav.length - 44);
  assert.equal(wav.readUInt32LE(4), wav.length - 8);
  assert.ok(wav.length > 44 && wav.length < 960044);
});
