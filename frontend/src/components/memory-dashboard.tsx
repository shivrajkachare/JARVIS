"use client";

import { useReducer, useState, type FormEvent } from "react";
import { fixtureMemories, updateMemoryPreview, type MemoryPreviewState } from "@/lib/memory-preview.mjs";

function MemoryEditor({ text, onSave }: { text: string; onSave: (value: string) => void }) {
  const [draft, setDraft] = useState(text);
  const changed = draft !== text;
  return <form onSubmit={(event: FormEvent<HTMLFormElement>) => {
    event.preventDefault();
    if (changed) onSave(draft);
  }}>
    <label>Sample text (single line)
      <input name="text" value={draft} onChange={event => setDraft(event.target.value)}
        required maxLength={512} style={{ display: "block", width: "100%", boxSizing: "border-box", margin: "8px 0", padding: "10px", color: "inherit", background: "#121619" }} />
    </label>
    <p>{changed ? "Unsaved changes" : "No unsaved changes"}</p>
    <button type="submit" className="task-primary" disabled={!changed}>Save sample</button>
  </form>;
}

export default function MemoryDashboard() {
  const [{ items, notice, error }, dispatch] = useReducer(updateMemoryPreview, undefined,
    (): MemoryPreviewState => ({ items: fixtureMemories() }));
  const [confirm, setConfirm] = useState<string | null>(null);

  return <main className="feature-page">
    <header className="feature-heading"><h1>Memory</h1><span className="mode-pill mode-fixture"><span />FIXTURE MODE</span></header>
    <p className="feature-intro">Edit or delete synthetic examples only. Do not enter personal information. Changes stay in this tab until reload and are never sent to a service.</p>
    <div role="status" className="task-feedback">{notice}</div>
    {error && <p role="alert" className="task-error">{error}</p>}
    {items.length === 0 && <p className="feature-intro">No sample memories remain. Reload to reset the preview.</p>}
    <ul className="task-list">{items.map(item => <li key={item.id}>
      <section className="task-detail" aria-label={`Sample memory ${item.id}`}>
        <p>Sample memory · Revision {item.revision}</p>
        <MemoryEditor key={item.revision} text={item.text} onSave={text => {
          dispatch({ type: "edit", id: item.id, revision: item.revision, text });
          setConfirm(null);
        }} />
        <fieldset className="decision-box"><legend>Delete sample</legend>
          {confirm === item.id ? <>
            <p>Remove this sample from this tab?</p>
            <button type="button" onClick={() => {
              dispatch({ type: "delete", id: item.id, revision: item.revision }); setConfirm(null);
            }}>Confirm delete</button>
            <button type="button" onClick={() => setConfirm(null)}>Cancel</button>
          </> : <button type="button" onClick={() => setConfirm(item.id)}>Delete sample</button>}
        </fieldset>
      </section>
    </li>)}</ul>
  </main>;
}
