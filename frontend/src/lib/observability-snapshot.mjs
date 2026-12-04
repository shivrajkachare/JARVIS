// Only the local, non-HTTP snapshot format is accepted. No network, persistence or raw rendering.
const ports = Object.freeze({
  'identity-security': 8101, 'assistant-conversation': 8102, 'task-automation': 8103,
  'ai-intelligence': 8201, 'voice-processing': 8202, 'desktop-reserved': 8203,
  postgresql: 5432, 'kafka-broker': 9092, 'kafka-controller': 9093, web: 3000,
});
const limits = Object.freeze({ Available_MB: 2 ** 32 - 1, Commit_Percent: 100,
  PagesInputPersec: Number.MAX_SAFE_INTEGER, CPU_Percent: 100, WorkspaceFree_MiB: Number.MAX_SAFE_INTEGER });
const invalid = () => new Error('Invalid or incomplete local diagnostics snapshot.');

export function parseSnapshot(input) {
  if (typeof input !== 'string' || input.length > 8192 || /[\x00-\x08\x0b\x0c\x0e-\x1f\x7f]/.test(input)) throw invalid();
  const lines = input.trim().split(/\r?\n/);
  let index = 0;
  const take = () => lines[index++];
  const expect = value => { if (take() !== value) throw invalid(); };
  const metric = key => {
    const line = take();
    if (!line?.startsWith(`${key}=`)) throw invalid();
    const value = line.slice(key.length + 1);
    if (!/^(0|[1-9]\d{0,15})$/.test(value) || Number(value) > limits[key]) throw invalid();
    return Number(value);
  };
  expect('===== JARVIS LOCAL DIAGNOSTICS =====');
  const stamp = take();
  if (!/^TimestampUTC=\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}\.\d{7}Z$/.test(stamp ?? '')) throw invalid();
  const date = new Date(stamp.slice(13));
  if (!Number.isFinite(date.getTime()) || date.toISOString().slice(0, 19) !== stamp.slice(13, 32)) throw invalid();
  let availableMB = null, commitPercent = null, pagesInputPersec = null, cpuPercent = null;
  if (lines[index] === 'MEMORY_COUNTERS=UNKNOWN') index++;
  else {
    availableMB = metric('Available_MB'); commitPercent = metric('Commit_Percent');
    pagesInputPersec = metric('PagesInputPersec');
  }
  if (lines[index] === 'CPU_COUNTER=UNKNOWN') index++;
  else cpuPercent = metric('CPU_Percent');
  let workspaceFreeMiB = null;
  // Snapshots produced before disk reporting proceed directly to the port inventory.
  if (lines[index] === 'DISK_COUNTER=UNKNOWN') index++;
  else if (lines[index]?.startsWith('WorkspaceFree_MiB=')) workspaceFreeMiB = metric('WorkspaceFree_MiB');
  expect('===== PORT INVENTORY (NOT SERVICE HEALTH) =====');
  const unknown = lines[index] === 'PORT_INVENTORY=UNKNOWN';
  if (unknown) index++;
  const listeners = Object.entries(ports).map(([service, port]) => {
    if (unknown) return { service, port, state: 'UNKNOWN' };
    const prefix = `${service} ${port}: `;
    const line = take();
    if (!line?.startsWith(prefix)) throw invalid();
    const state = line.slice(prefix.length);
    const present = service === 'desktop-reserved' ? 'UNEXPECTED_LISTENER_REVIEW_REQUIRED' : 'LISTENER_PRESENT';
    if (state !== present && state !== 'NO_LISTENER_OBSERVED') throw invalid();
    return { service, port, state };
  });
  expect('Desktop has no HTTP listener by design.');
  expect('PostgreSQL and Kafka protocol health, ownership and credentials are not checked.');
  expect('HTTP_PROBES=NOT_REQUESTED');
  expect('OBSERVABILITY_SNAPSHOT=COMPLETE');
  if (index !== lines.length) throw invalid();
  return { timestamp: date.toISOString(), availableMB, commitPercent, pagesInputPersec, cpuPercent, workspaceFreeMiB, listeners };
}
