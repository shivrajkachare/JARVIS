import test from 'node:test';
import assert from 'node:assert/strict';
import { SECTIONS, initialPreview, updatePreview } from '../src/preview-state.mjs';
const navigate = (state, section) => updatePreview(state, { type: 'navigate', section });
test('all seven sections and invalid navigation', () => {
  const state = initialPreview();
  assert.equal(SECTIONS.length, 7);
  for (const section of SECTIONS) assert.equal(navigate(state, section).section, section);
  assert.equal(navigate(state, 'Unknown'), state);
});
test('chat produces only explicit fixture replies', () => {
  const state = initialPreview();
  const next = updatePreview(state, { type: 'send', text: '  sample  ' });
  assert.equal(next.messages[0].text, 'sample');
  assert.match(next.messages[1].text, /^Fixture response:/);
  assert.equal(state.messages.length, 0);
  assert.equal(navigate(next, 'Settings').messages, next.messages);
});
test('invalid or off-section messages are ignored', () => {
  const state = initialPreview();
  for (const text of ['', '   ', 123, 'x'.repeat(4001)]) assert.equal(updatePreview(state, { type: 'send', text }), state);
  const other = navigate(state, 'Voice');
  assert.equal(updatePreview(other, { type: 'send', text: 'sample' }), other);
});
test('sample history is bounded at 100 messages', () => {
  let state = initialPreview();
  for (let i = 0; i < 51; i++) state = updatePreview(state, { type: 'send', text: 'sample' });
  assert.equal(state.messages.length, 100);
});
test('review changes only one pending sample task', () => {
  const state = navigate(initialPreview(), 'Tasks');
  const next = updatePreview(state, { type: 'decide', id: 1, decision: 'APPROVED' });
  assert.equal(next.tasks[0].state, 'APPROVED');
  assert.equal(next.tasks[1].state, 'PENDING');
  assert.equal(state.tasks[0].state, 'PENDING');
  assert.equal(updatePreview(next, { type: 'decide', id: 1, decision: 'REJECTED' }), next);
  assert.equal(updatePreview(next, { type: 'decide', id: 99, decision: 'APPROVED' }), next);
  assert.equal(updatePreview(next, { type: 'decide', id: 2, decision: 'EXECUTE' }), next);
  const rejected = updatePreview(next, { type: 'decide', id: 2, decision: 'REJECTED' });
  assert.equal(rejected.tasks[1].state, 'REJECTED');
});
test('no execution transition; reset restores independent samples', () => {
  const state = initialPreview();
  assert.equal(updatePreview(state, { type: 'execute', id: 1 }), state);
  assert.equal(updatePreview(state, { type: 'decide', id: 1, decision: 'APPROVED' }), state);
  assert.deepEqual(updatePreview(navigate(state, 'Settings'), { type: 'reset' }), state);
  assert.notEqual(initialPreview().tasks, state.tasks);
});
