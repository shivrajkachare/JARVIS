"use client";

import { useReducer } from "react";
import { samples, updateDesktopPreview, type PreviewState } from "@/lib/desktop-preview.mjs";

const initial: PreviewState = { stage: "idle", sample: null };

export default function DesktopPreview() {
  const [state, dispatch] = useReducer(updateDesktopPreview, initial);
  const selected = samples.find(item => item.id === state.sample);

  return <main className="feature-page">
    <header className="feature-heading"><h1>Desktop</h1><span className="mode-pill mode-fixture">FIXTURE MODE</span></header>
    <p className="feature-intro">Review synthetic actions only. No applications open, files change, screenshots are captured, or requests are sent. Preview approval is not Java authorization.</p>
    <div className="preview-actions" aria-label="Sample actions">{samples.map(item =>
      <button key={item.id} type="button" disabled={state.stage !== "idle"}
        onClick={() => dispatch({ type: "review", id: item.id })}>{item.label}</button>)}</div>
    {selected && <section className="preview-card" aria-label="Review sample action">
      <h2>{selected.label}</h2><p>Target: {selected.target}</p>
      <p role="status">Preview state: {state.stage}</p>
      <div className="preview-actions">
        {state.stage === "review" && <>
          <button type="button" className="task-primary" onClick={() => dispatch({ type: "approve" })}>Approve sample</button>
          <button type="button" onClick={() => dispatch({ type: "reject" })}>Reject sample</button>
        </>}
        {state.stage === "approved" && <button type="button" onClick={() => dispatch({ type: "simulate" })}>Simulate action</button>}
        <button type="button" onClick={() => dispatch({ type: "reset" })}>Reset preview</button>
      </div>
      {state.stage === "simulated" && <p>Simulation completed. No desktop action was performed.</p>}
    </section>}
  </main>;
}
