import test from 'node:test';
import assert from 'node:assert/strict';
import { defaultRoles, parseRoles, rankJobs, experience, prepareProfile, changeProfile } from '../src/lib/job-enhancement.ts';

test('equivalent titles ranked and no-skill jobs remain reviewable', () => {
  const jobs = [{ title: 'Other', coverage: 1 }, { title: 'BACKEND DEVELOPER', coverage: 0 }, { title: 'Java Developer', coverage: 0 }];
  const rank = mode => rankJobs(jobs, defaultRoles, mode, true, j => j.title, j => j.coverage).map(x => x.index);
  assert.deepEqual(rank('ROLE'), [2,1,0]);
  assert.deepEqual(rank('SKILL'), [0,2,1]);
  assert.deepEqual(rank('COMBINED'), [2,1,0]);
});
test('custom roles validate priority, duplicate and malformed input', () => {
  assert.deepEqual(parseRoles(' Backend Developer | 2\nJava Developer | 1'), [['Backend Developer',2],['Java Developer',1]]);
  for (const text of ['','Java | 0','Java | 1 | 2','Java | 1\nJAVA | 2']) assert.throws(() => parseRoles(text));
});
test('employment overlap, gaps and future dates', () => {
  const jobs = [{start:'2024-01-01',end:'2024-01-10',relevant:false},{start:'2024-01-05',end:'2024-01-15',relevant:true},{start:'2024-01-20',end:null,relevant:true},{start:'2025-01-01',end:null,relevant:true}];
  assert.deepEqual(experience(jobs,'2024-01-21'),{totalDays:17,relevantDays:13});
  assert.throws(() => experience(jobs,'2024-02-30'));
  assert.throws(() => experience([{start:'2024-01-10',end:'2024-01-01',relevant:true}],'2024-01-21'));
});
test('daily proposal deduplicated and wording keeps sample facts', () => {
  const first = prepareProfile([], '2026-12-03');
  assert.deepEqual(prepareProfile(first, '2026-12-03'), first);
  const next = prepareProfile(first, '2026-12-04');
  assert.notEqual(next[0].proposed.headline,next[1].proposed.headline);
  assert.equal(next[1].totalDays,next[0].totalDays+1);
  for(const row of next) assert.match(row.proposed.summary,/Java and SQL/);
});
test('sample completion requires current approval; rejection and stale rows held', () => {
  const day = '2026-12-03'; const first = prepareProfile([],day);
  assert.throws(() => changeProfile(first,day,'Manually completed'));
  const rejected = changeProfile(first,day,'Rejected');
  assert.throws(() => changeProfile(rejected,day,'Approved'));
  const completed = changeProfile(changeProfile(first,day,'Approved'),day,'Manually completed');
  const next = prepareProfile(completed,'2026-12-04');
  assert.deepEqual(next[1].previous,completed[0].proposed);
  assert.throws(() => changeProfile(next,day,'Approved'));
});
