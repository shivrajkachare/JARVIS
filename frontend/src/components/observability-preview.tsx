"use client";

import { useState } from "react";
import { parseSnapshot, type ObservabilitySnapshot } from "../lib/observability-snapshot.mjs";

const labels: Record<string, string> = {
  LISTENER_PRESENT: "Listener present — protocol health unknown",
  NO_LISTENER_OBSERVED: "No listener observed",
  UNEXPECTED_LISTENER_REVIEW_REQUIRED: "Unexpected listener — review required",
  UNKNOWN: "Measurement unavailable",
};

export default function ObservabilityPreview() {
  const [input, setInput] = useState("");
  const [snapshot, setSnapshot] = useState<ObservabilitySnapshot | null>(null);
  const [error, setError] = useState(false);
  function load() {
    try {
      setSnapshot(parseSnapshot(input));
      setError(false);
    } catch {
      setSnapshot(null);
      setError(true);
    } finally {
      setInput("");
    }
  }
  return <section className="preview-card">
    <h2>Local monitoring snapshot</h2>
    <p>Manually imported operator observations, not continuous monitoring or verified service health. No data is sent or stored by this component.</p>
    <label htmlFor="diagnostic-snapshot">Paste the complete Get-JarvisObservability.ps1 output (without HTTP probes).</label>
    <textarea id="diagnostic-snapshot" rows={5} maxLength={8192} value={input} onChange={event => setInput(event.target.value)} style={{width: "100%"}} />
    <button type="button" disabled={!input.trim()} onClick={load}>Load snapshot</button>{" "}
    <button type="button" onClick={() => { setSnapshot(null); setInput(""); setError(false); }}>Clear snapshot</button>
    {error && <p role="alert">Invalid or incomplete snapshot. Copy only the diagnostics output.</p>}
    {snapshot && <div aria-live="polite">
      <p>Observed at {snapshot.timestamp} (UTC). This is a historical snapshot; refresh manually.</p>
      <dl>
        <dt>Available RAM (MB)</dt><dd>{snapshot.availableMB ?? "Unknown"}</dd>
        <dt>CPU utilization (%)</dt><dd>{snapshot.cpuPercent ?? "Unknown"}</dd>
        <dt>Committed memory (%)</dt><dd>{snapshot.commitPercent ?? "Unknown"}</dd>
        <dt>Pages input/sec</dt><dd>{snapshot.pagesInputPersec ?? "Unknown"}</dd>
        <dt>Free workspace disk (MiB)</dt><dd>{snapshot.workspaceFreeMiB ?? "Unknown"}</dd>
      </dl>
      <h3>Local listener inventory</h3>
      <ul className="task-list">{snapshot.listeners.map(item => <li key={item.service}>
        <strong>{item.service} ({item.port})</strong><p>{labels[item.state]}</p>
      </li>)}</ul>
      <p>Desktop has no HTTP listener by design. PostgreSQL and Kafka protocol health are not checked.</p>
    </div>}
  </section>;
}
