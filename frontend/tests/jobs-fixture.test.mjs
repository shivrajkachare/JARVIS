import test from "node:test";
import assert from "node:assert/strict";
import { updateJobs, match, draft, openFollowUps, localDay, dailySummary } from "../src/lib/jobs-fixture.ts";

const at = new Date(2026, 11, 3, 12).getTime();
const listing = { employer: "Sample Labs", title: "Engineer", requisition: "R1", required: "java, python", preferred: "sql", months: "24" };
const start = () => updateJobs([], { kind: "add", listing, at });
const stage = (jobs, next, confirmed) => updateJobs(jobs, { kind: "stage", at, index: 0,
  revision: jobs[0].history.length, stage: next, confirmed });
const note = (jobs, label, fields = {}) => updateJobs(jobs, { kind: "note", at, index: 0,
  revision: jobs[0].history.length, label, ...fields });

test("manual intake deduplicates vacancy and distinguishes verified skills from missing evidence", () => {
  const jobs = start();
  assert.throws(() => updateJobs(jobs, { kind: "add", listing: { ...listing, employer: " sample  LABS " }, at }));
  assert.deepEqual(match(jobs[0]).required.map(x => Boolean(x.evidence)), [true, false]);
  assert.match(match(jobs[0]).experience, /below minimum/);
  for (const kind of ["Application", "Recruiter message", "Referral request"]) {
    assert.match(draft(jobs[0], kind), /java, sql/);
    assert.doesNotMatch(draft(jobs[0], kind), /python/);
  }
});

test("tracks reservations, held submissions, reminders, interviews and daily activity", () => {
  let jobs = stage(stage(start(), "Shortlisted"), "Preparing");
  jobs = stage(jobs, "Submission uncertain");
  assert.throws(() => stage(jobs, "Preparing"));
  assert.throws(() => stage(jobs, "Applied", false));
  jobs = stage(jobs, "Applied", true);
  jobs = note(jobs, "Response received");
  assert.throws(() => note(jobs, "Follow-up due", { due: at }));
  jobs = note(jobs, "Follow-up due", { due: at + 60000 });
  const related = openFollowUps(jobs[0])[0].revision;
  jobs = note(jobs, "Follow-up completed", { related });
  assert.throws(() => note(jobs, "Follow-up completed", { related }));
  jobs = note(jobs, "Interview scheduled", { due: at + 90000 });
  assert.equal(jobs[0].stage, "Interview");
  assert.deepEqual(openFollowUps(jobs[0]), []);
  assert.equal(new Map(dailySummary(jobs, localDay(at))).get("Applied"), 1);
  assert.deepEqual(dailySummary(jobs, "2026-12-02"), []);
  assert.throws(() => updateJobs(jobs, { kind: "stage", at, index: 0, revision: 1, stage: "Closed" }));
});
