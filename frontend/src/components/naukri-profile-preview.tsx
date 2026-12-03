"use client";
import { useState } from "react";
import { changeProfile, experience, prepareProfile, sampleEmployment, type Proposal } from "@/lib/job-enhancement";

export default function NaukriProfilePreview({ day }: { day: string }) {
  const [history, setHistory] = useState<Proposal[]>([]);
  const [schedule, setSchedule] = useState("09:00");
  const [savedSchedule, saveSchedule] = useState("");
  const [message, setMessage] = useState("");
  const latest = history[history.length - 1];
  let duration = "Select a valid date.";
  try { const exp = experience(sampleEmployment, day); duration = `${exp.totalDays} days total · ${exp.relevantDays} days relevant`; } catch { /* invalid date */ }
  function apply(next: () => Proposal[]) {
    try { setHistory(next()); setMessage("Recorded in this preview only."); }
    catch (error) { setMessage(error instanceof Error ? error.message : "Sample update unavailable."); }
  }
  return <section className="decision-box" aria-label="Naukri Profile Manager">
    <h2>Naukri Profile Manager — fixture</h2>
    <p>Fictional employment and skills only. No account access, profile changes or scheduled background activity.</p>
    <p>Preparation date: {day || "Not selected"}. Use the Daily summary date below.</p>
    <p>Calculated sample experience: {duration} (inclusive calendar days; overlaps counted once).</p>
    <label>Daily preparation time <input type="time" value={schedule} onChange={event => setSchedule(event.target.value)} /></label>
    <button type="button" disabled={!schedule} onClick={() => saveSchedule(schedule)}>Save sample schedule</button>
    {savedSchedule && <p>Sample daily time: {savedSchedule} (browser local time; not scheduled).</p>}
    <button type="button" disabled={!day} onClick={() => apply(() => prepareProfile(history, day))}>Prepare daily profile preview</button>
    {latest && <>
      <p>Proposal date: {latest.day} · {latest.state}</p>
      <h3>Previous headline and summary</h3><p>{latest.previous.headline}</p><p>{latest.previous.summary}</p>
      <h3>Proposed headline and summary</h3><p>{latest.proposed.headline}</p><p>{latest.proposed.summary}</p>
      {latest.day === day && latest.state === "Pending" && <>
        <button type="button" onClick={() => apply(() => changeProfile(history, day, "Approved"))}>Approve sample update</button>
        <button type="button" onClick={() => apply(() => changeProfile(history, day, "Rejected"))}>Reject sample update</button>
      </>}
      {latest.day === day && latest.state === "Approved" && <button type="button" onClick={() => apply(() => changeProfile(history, day, "Manually completed"))}>Record sample manual completion</button>}
      <details><summary>Update history</summary><ul>{history.map(item => <li key={item.day}>{item.day} · {item.state}</li>)}</ul></details>
    </>}
    <p role="status" className="task-feedback">{message}</p>
  </section>;
}
