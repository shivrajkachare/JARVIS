"use client";

import { useCallback, useEffect, useReducer, useState, type FormEvent } from "react";
import { createId } from "@/lib/assistant-api.mjs";
import { effectiveState, updatePreview, type PreviewTask, type PreviewTemplate } from "@/lib/task-preview";

type Filter = "All tasks" | "Pending approvals" | "Scheduled";
const filters: Filter[] = ["All tasks", "Pending approvals", "Scheduled"];
const formatDate = new Intl.DateTimeFormat("en-GB", {
  dateStyle: "medium", timeStyle: "medium", timeZone: "UTC",
});
function Timestamp({ value }: { value: string }) {
  return <time dateTime={value}>{formatDate.format(new Date(value))} UTC</time>;
}

export default function TaskDashboard({ seed, templates, initialTime }: {
  seed: PreviewTask[]; templates: PreviewTemplate[]; initialTime: number;
}) {
  const [{ tasks, notice, error }, dispatch] = useReducer(updatePreview, { tasks: seed });
  const [filter, setFilter] = useState<Filter>("All tasks");
  const [selectedId, select] = useState<string | null>(null);
  const [now, setNow] = useState(initialTime);
  const pending = tasks.filter(task => effectiveState(task, now) === "PENDING");
  const scheduled = tasks.filter(task => task.schedule);
  const groups = { "All tasks": tasks, "Pending approvals": pending, Scheduled: scheduled };

  // Refresh exclusive deadlines even when the user leaves a review open.
  useEffect(() => {
    let next = Infinity;
    for (const { view } of tasks) {
      if (view.state !== "PENDING" && view.state !== "APPROVED") continue;
      for (const value of [view.revision.expiresAt, view.approvalExpiresAt]) {
        const deadline = value ? Date.parse(value) : NaN;
        if (deadline > now) next = Math.min(next, deadline);
      }
    }
    if (Number.isFinite(next)) {
      const timer = window.setTimeout(() => setNow(Date.now()), Math.max(0, next - Date.now()));
      return () => window.clearTimeout(timer);
    }
  }, [tasks, now]);

  function create(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    const fields = new FormData(form);
    const template = templates.find(item => item.action.operation === fields.get("operation"));
    const hours = Number(fields.get("hours"));
    const title = String(fields.get("title") ?? "").trim();
    if (!template || ![1, 24, 168].includes(hours)) return;
    const at = Date.now();
    const id = createId();
    dispatch({ type: "create", title, action: template.action, id, now: at,
      expiresAt: new Date(at + hours * 3_600_000).toISOString() });
    if (title && title.length <= 80) {
      form.reset();
      setFilter("All tasks");
      select(id);
    }
    setNow(at);
  }

  const decide = useCallback((task: PreviewTask, decision: "APPROVE" | "REJECT") => {
    const at = Date.now();
    dispatch({ type: "decide", id: task.view.id, revision: task.view.revision.number, decision, now: at });
    setNow(at);
  }, [dispatch, setNow]);

  return <main className="feature-page">
    <header className="feature-heading"><h1>Tasks</h1><span className="mode-pill mode-fixture"><span />FIXTURE MODE</span></header>
    <p className="feature-intro">Sample tasks and decisions stay in this tab until reload. Scheduled entries and execution history are examples. No actions run.</p>
    <details className="create-task">
      <summary>Create a fixture task</summary>
      <form onSubmit={create}>
        <label>Task name<input name="title" required maxLength={80} placeholder="Weekend reading" /></label>
        <label>Sample action<select name="operation">{templates.map(item =>
          <option key={item.action.operation} value={item.action.operation}>{item.label}</option>)}</select></label>
        <label>Revision expires in<select name="hours" defaultValue="24">
          <option value="1">1 hour</option><option value="24">1 day</option><option value="168">7 days</option>
        </select></label>
        <button type="submit" className="task-primary">Create for review</button>
      </form>
    </details>
    <div className="task-filters" role="group" aria-label="Task filters">{filters.map(item =>
      <button key={item} type="button" aria-pressed={filter === item} onClick={() => setFilter(item)}>
        {item} <span>{groups[item].length}</span>
      </button>)}</div>
    <div role="status" className="task-feedback">{notice}</div>
    {error && <p role="alert" className="task-error">{error}</p>}
    {groups[filter].length === 0 && <p className="feature-intro">No {filter === "Pending approvals" ? "tasks awaiting approval" : "tasks in this view"}.</p>}
    <ul className="task-list">{groups[filter].map(task => {
      const { id, revision, approvalExpiresAt } = task.view;
      const state = effectiveState(task, now);
      const open = selectedId === id;
      return <li key={id}>
        <h2><button className="task-row" aria-expanded={open} aria-controls={`details-${id}`}
          type="button" onClick={() => select(open ? null : id)}>
          <span className="task-name">{task.title}<small>{task.schedule ? task.schedule.recurrence + " schedule" : "Unscheduled"} · Revision {revision.number}</small></span>
          <span className="task-state" data-state={state}>{state.toLowerCase()}</span>
          <span aria-hidden="true">{open ? "−" : "+"}</span>
        </button></h2>
        {task.schedule && <p className="schedule-line">Sample due time · <Timestamp value={task.schedule.dueAt} /> ({task.schedule.zone})</p>}
        <section id={`details-${id}`} hidden={!open} className="task-detail" aria-label={`Review ${task.title}`}>
          <dl><dt>Action</dt><dd>{revision.action.operation}</dd><dt>Target</dt><dd>{revision.action.target}</dd>
            <dt>Parameters digest</dt><dd>{revision.action.parametersDigest}</dd>
            <dt>Revision expires</dt><dd><Timestamp value={revision.expiresAt} /></dd>
            {approvalExpiresAt && <><dt>Approval expires</dt><dd><Timestamp value={approvalExpiresAt} /></dd></>}
          </dl>
          {state === "PENDING" && <fieldset className="decision-box"><legend>Review revision {revision.number}</legend>
            <p>Fixture approval lasts until the revision expires.</p>
            <button type="button" className="task-primary" onClick={() => decide(task, "APPROVE")}>Approve fixture task</button>
            <button type="button" onClick={() => decide(task, "REJECT")}>Reject fixture task</button>
          </fieldset>}
          <div className="task-histories">
            <section><h3>Task lifecycle</h3><ol>{task.history.map(entry =>
              <li key={entry.label}>{entry.label}<Timestamp value={entry.at} /></li>)}</ol></section>
            <section><h3>Sample execution history</h3>{task.execution.length ? <ol>{task.execution.map(entry =>
              <li key={entry.at}>{entry.state.toLowerCase()}<Timestamp value={entry.at} /></li>)}</ol>
              : <p>No execution entries.</p>}</section>
          </div>
        </section>
      </li>;
    })}</ul>
  </main>;
}
