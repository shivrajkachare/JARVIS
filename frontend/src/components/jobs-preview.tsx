"use client";

import { useReducer, useState, type FormEvent } from "react";
import { dailySummary, draft, draftKinds, localDay, match, openFollowUps, transitions, updateJobs,
  type Action, type Job, type Listing } from "@/lib/jobs-fixture";

import NaukriProfilePreview from "@/components/naukri-profile-preview";
import { defaultRoles, parseRoles, rankJobs, type MatchMode, type Role } from "@/lib/job-enhancement";

const sample: Listing = { employer: "Example Labs", title: "Platform Engineer", requisition: "sample-01",
  required: "java, python", preferred: "sql", months: "24" };
const fields = { employer: "Employer", title: "Role", requisition: "Requisition key", required: "Required skills",
  preferred: "Preferred skills", months: "Minimum experience (months)" } as const;

function reduce(state: { jobs: Job[]; index: number; message: string }, action: Action | { kind: "select"; index: number }) {
  if (action.kind === "select") return { ...state, index: action.index, message: "" };
  try {
    const jobs = updateJobs(state.jobs, action);
    return { jobs, index: action.kind === "add" ? jobs.length - 1 : action.index, message: "Recorded in this fixture." };
  } catch (error) {
    return { ...state, message: error instanceof Error ? error.message : "Could not record change." };
  }
}

export default function JobsPreview({ initialTime }: { initialTime: number }) {
  const [{ jobs, index, message }, dispatch] = useReducer(reduce, initialTime, at => ({
    jobs: updateJobs([], { kind: "add", listing: sample, at }), index: 0, message: "",
  }));
  const [day, setDay] = useState(localDay(initialTime));
  const [mode, setMode] = useState<MatchMode>("ROLE");
  const [prioritize, setPrioritize] = useState(false);
  const [roles, setRoles] = useState<readonly Role[]>(defaultRoles);
  const [roleDraft, setRoleDraft] = useState(defaultRoles.map(([title, priority]) => `${title} | ${priority}`).join("\n"));
  const [roleError, setRoleError] = useState("");
  const ranked = rankJobs(jobs, roles, mode, prioritize, item => item.listing.title, item => {
    const result = match(item);
    const skills = [...result.required, ...result.preferred];
    return skills.length ? skills.filter(skill => skill.evidence).length / skills.length : 0;
  });
  const job = jobs[index];
  const coverage = match(job);
  const summary = dailySummary(jobs, day);

  function add(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const value = (key: keyof Listing) => String(data.get(key) ?? "");
    dispatch({ kind: "add", at: Date.now(), listing: { employer: value("employer"), title: value("title"),
      requisition: value("requisition"), required: value("required"), preferred: value("preferred"), months: value("months") } });
  }

  return <main className="feature-page">
    <header className="feature-heading"><h1>Jobs</h1><span className="mode-pill mode-fixture">FIXTURE MODE</span></header>
    <p className="feature-intro">Use fictional listings. Changes last until reload. Drafts stay in this browser session.</p>
    <details className="create-task"><summary>Add a manual listing</summary><form onSubmit={add}>
      {Object.entries(fields).map(([name, label]) => <label key={name}>{label}
        <input name={name} required={["employer", "title", "requisition"].includes(name)}
          type={name === "months" ? "number" : "text"} min={0} max={960}
          maxLength={name === "requisition" ? 80 : ["required","preferred"].includes(name) ? 1959 : 160}
          placeholder={name.endsWith("ferred") || name === "required" ? "Comma-separated skills" : undefined} /></label>)}
      <button className="task-primary">Add opportunity</button>
    </form></details>
    <p role="status" className="task-feedback">{message}</p>
    <section className="decision-box"><h2>Matching preferences</h2>
      <p>All manually entered jobs stay reviewable, including jobs with no verified matching skills.</p>
      <label>Matching mode <select value={mode} onChange={event => setMode(event.target.value as MatchMode)}>
        <option value="ROLE">Role-based</option><option value="SKILL">Skill-based</option><option value="COMBINED">Combined</option>
      </select></label>
      <label><input type="checkbox" checked={prioritize} onChange={event => setPrioritize(event.target.checked)} /> Prioritize verified skills within role priority</label>
      <details><summary>Configure equivalent roles</summary><label>One role | priority per line (1 = highest)
        <textarea rows={6} value={roleDraft} maxLength={14000} onChange={event => setRoleDraft(event.target.value)} style={{width:"100%",display:"block",color:"inherit",background:"var(--panel-2)"}} />
      </label><button type="button" onClick={() => { try { setRoles(parseRoles(roleDraft)); setRoleError(""); } catch (error) { setRoleError(error instanceof Error ? error.message : "Invalid roles."); } }}>Save sample roles</button>
      {roleError && <p role="alert" className="task-error">{roleError}</p>}</details>
    </section>
    <h2>Opportunities</h2><ul className="task-list">{ranked.map(({job: item, index: i, priority}) => <li key={i}>
      <button className="task-row" aria-pressed={index === i} onClick={() => dispatch({ kind: "select", index: i })}>
        <span className="task-name">{item.listing.title}<small>{item.listing.employer} · {item.listing.requisition} · {priority < 4 ? `Role priority ${priority}` : "Manual review"}</small></span>
        <span className="task-state">{item.stage}</span></button></li>)}</ul>
    <section className="preview-card" key={index}><h2>{job.listing.title} · {job.listing.employer}</h2>
      <p>Current status · {job.stage}</p><h3>Skill match</h3>
      {(["required", "preferred"] as const).map(group => <p key={group}><strong>{group === "required" ? "Required" : "Preferred"}</strong>{" · "}
        {coverage[group].map(s => `${s.skill} (${s.evidence ?? "missing evidence"})`).join(", ") || "None specified"}</p>)}
      <p>{coverage.experience}</p>
      <h3>Review drafts</h3>{draftKinds.map(kind => <details key={kind}><summary>{kind}</summary><p>{draft(job, kind)}</p></details>)}
      <JobTracking job={job} index={index} dispatch={dispatch} key={job.history.length} />
      <details><summary>Activity history</summary><ol>{job.history.map((e, i) => <li key={i}>{e.label} · {new Date(e.at).toLocaleString()}
        {e.due && <> · due {new Date(e.due).toLocaleString()}</>}</li>)}</ol></details>
    </section>
    <NaukriProfilePreview day={day} />
    <section className="decision-box"><h2>Daily summary</h2><label>Local date <input type="date" value={day}
      onChange={event => setDay(event.target.value)} /></label>
      {summary.length ? <ul>{summary.map(([label, count]) => <li key={label}>{label} · {count}</li>)}</ul> : <p>No activity for this date.</p>}
    </section>
  </main>;
}

function JobTracking({ job, index, dispatch }: { job: Job; index: number; dispatch: (action: Action) => void }) {
  const [when, setWhen] = useState("");
  const [confirmed, setConfirmed] = useState(false);
  const revision = job.history.length;
  return <fieldset className="decision-box"><legend>Record manual progress</legend>
    {job.stage === "Submission uncertain" && <label><input type="checkbox" checked={confirmed}
      onChange={event => setConfirmed(event.target.checked)} /> I checked the manual outcome.</label>}
    <div className="preview-actions">{transitions[job.stage].map(stage => <button key={stage}
      disabled={job.stage === "Submission uncertain" && !confirmed}
      onClick={() => dispatch({ kind: "stage", index, revision, stage, confirmed, at: Date.now() })}>
      {stage === "Preparing" ? "Reserve application" : stage === "Applied" ? "Record applied" : stage}</button>)}</div>
    {(job.stage === "Applied" || job.stage === "Interview") && <>
      <button onClick={() => dispatch({ kind: "note", index, revision, label: "Response received", at: Date.now() })}>Record response</button>
      <label>Appointment time <input type="datetime-local" value={when} onChange={event => setWhen(event.target.value)} /></label>
      {(["Interview scheduled", "Follow-up due"] as const).map(label => <button key={label} disabled={!when}
        onClick={() => dispatch({ kind: "note", index, revision, label, due: new Date(when).getTime(), at: Date.now() })}>
        {label === "Follow-up due" ? "Schedule follow-up" : "Schedule interview"}</button>)}
      {openFollowUps(job).map(item => <button key={item.revision} onClick={() => dispatch({ kind: "note", index, revision,
        label: "Follow-up completed", related: item.revision, at: Date.now() })}>Complete follow-up · {new Date(item.due).toLocaleString()}</button>)}
    </>}
  </fieldset>;
}
