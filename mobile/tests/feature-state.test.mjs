import test from 'node:test';
import assert from 'node:assert/strict';
import { DESKTOP_ACTIONS, initialFeatures, updateFeatures as update } from '../src/feature-state.mjs';
test('memory validation, deletion and reset', () => {
  const start = initialFeatures();
  for (const text of ['', '  ', 'x'.repeat(513), null]) assert.equal(update(start, { type: 'memory-save', text }), start);
  const saved = update(start, { type: 'memory-save', text: ' sample ' });
  assert.equal(saved.memory, 'sample');
  assert.equal(update(saved, { type: 'memory-delete' }).memory, null);
  assert.deepEqual(update(saved, { type: 'reset' }), start);
});
test('voice simulation is bounded and resettable', () => {
  let state = initialFeatures();
  for (let i = 0; i < 6; i++) state = update(state, { type: 'voice-next' });
  assert.equal(state.voice, 3);
  assert.equal(update(state, { type: 'voice-reset' }).voice, 0);
});
test('all desktop plans need sample approval; selection resets it', () => {
  for (const action of DESKTOP_ACTIONS) {
    const state = update(initialFeatures(), { type: 'desktop-select', action });
    assert.equal(update(state, { type: 'desktop-simulate' }), state);
    const approved = update(state, { type: 'desktop-decide', decision: 'APPROVED' });
    const simulated = update(approved, { type: 'desktop-simulate' });
    assert.equal(simulated.desktop.status, 'SIMULATED');
    assert.equal(update(simulated, { type: 'desktop-simulate' }), simulated);
    assert.equal(update(approved, { type: 'desktop-select', action }).desktop.status, 'PENDING');
  }
});
test('rejected and unknown desktop actions cannot simulate', () => {
  const state = initialFeatures();
  assert.equal(update(state, { type: 'desktop-select', action: 'cmd.exe' }), state);
  const rejected = update(state, { type: 'desktop-decide', decision: 'REJECTED' });
  assert.equal(update(rejected, { type: 'desktop-simulate' }), rejected);
  assert.equal(update(rejected, { type: 'desktop-decide', decision: 'APPROVED' }), rejected);
});
test('related roles can shortlist independently without skills', () => {
  const state = initialFeatures();
  const next = update(state, { type: 'job-shortlist', id: 2 });
  assert.equal(next.jobs[0].stage, 'DISCOVERED');
  assert.equal(next.jobs[1].stage, 'SHORTLISTED');
  assert.equal(state.jobs[1].stage, 'DISCOVERED');
  assert.deepEqual(update(next, { type: 'job-shortlist', id: 99 }), next);
});
