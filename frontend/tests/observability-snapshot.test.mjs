import test from 'node:test';
import assert from 'node:assert/strict';
import { parseSnapshot } from '../src/lib/observability-snapshot.mjs';
const fixture = `===== JARVIS LOCAL DIAGNOSTICS =====
TimestampUTC=2026-12-03T14:53:00.1234567Z
Available_MB=1500
Commit_Percent=78
PagesInputPersec=0
CPU_Percent=12
===== PORT INVENTORY (NOT SERVICE HEALTH) =====
identity-security 8101: NO_LISTENER_OBSERVED
assistant-conversation 8102: NO_LISTENER_OBSERVED
task-automation 8103: NO_LISTENER_OBSERVED
ai-intelligence 8201: NO_LISTENER_OBSERVED
voice-processing 8202: NO_LISTENER_OBSERVED
desktop-reserved 8203: NO_LISTENER_OBSERVED
postgresql 5432: LISTENER_PRESENT
kafka-broker 9092: NO_LISTENER_OBSERVED
kafka-controller 9093: NO_LISTENER_OBSERVED
web 3000: LISTENER_PRESENT
Desktop has no HTTP listener by design.
PostgreSQL and Kafka protocol health, ownership and credentials are not checked.
HTTP_PROBES=NOT_REQUESTED
OBSERVABILITY_SNAPSHOT=COMPLETE`;
test('complete Windows snapshot keeps listener observations distinct from health', () => {
  const result = parseSnapshot(fixture.replaceAll('\n', '\r\n'));
  assert.equal(result.timestamp, '2026-12-03T14:53:00.123Z');
  assert.equal(result.availableMB, 1500);
  assert.equal(result.pagesInputPersec, 0);
  assert.equal(result.listeners.length, 10);
  assert.equal(result.listeners.find(x => x.service === 'postgresql').state, 'LISTENER_PRESENT');
  assert.ok(!('healthy' in result.listeners[0]));
});
test('unknown counters and inventory remain unknown', () => {
  const raw = fixture.replace(/Available_MB=.*\nCommit_Percent=.*\nPagesInputPersec=.*/, 'MEMORY_COUNTERS=UNKNOWN')
    .replace('CPU_Percent=12', 'CPU_COUNTER=UNKNOWN')
    .replace(/identity-security 8101:[\s\S]*?web 3000: LISTENER_PRESENT/, 'PORT_INVENTORY=UNKNOWN');
  const result = parseSnapshot(raw);
  assert.equal(result.availableMB, null);
  assert.equal(result.cpuPercent, null);
  assert.ok(result.listeners.every(x => x.state === 'UNKNOWN'));
});
test('workspace free space supports old, measured, and unavailable snapshots', () => {
  const withDisk = value => fixture.replace('CPU_Percent=12', 'CPU_Percent=12\n' + value);
  assert.equal(parseSnapshot(fixture).workspaceFreeMiB, null);
  assert.equal(parseSnapshot(withDisk('WorkspaceFree_MiB=0')).workspaceFreeMiB, 0);
  assert.equal(parseSnapshot(withDisk('DISK_COUNTER=UNKNOWN')).workspaceFreeMiB, null);
  assert.throws(() => parseSnapshot(withDisk('WorkspaceFree_MiB=-1')));
  assert.throws(() => parseSnapshot(withDisk('WorkspaceFree_MiB=9007199254740992')));
});
test('rejects incomplete, repeated, invalid and out-of-range data', () => {
  for (const raw of [fixture.replace('OBSERVABILITY_SNAPSHOT=COMPLETE',''), fixture.replace('CPU_Percent=12','CPU_Percent=101'),
    fixture.replace('Available_MB=1500','Available_MB=-1'), fixture.replace('Commit_Percent=78','Commit_Percent=NaN'),
    fixture.replace('CPU_Percent=12','CPU_Percent=12\nCPU_Percent=3'), fixture.replace('2026-12-03','2026-02-30'),
    fixture.replace('postgresql 5432','postgresql 5433'), fixture.replace('LISTENER_PRESENT','HEALTHY'),
    fixture.replace('HTTP_PROBES=NOT_REQUESTED','HTTP_PROBES=COMPLETE'), fixture + '\nsecret-marker', 'x'.repeat(8193)]) {
    assert.throws(() => parseSnapshot(raw), /Invalid or incomplete/);
  }
});
test('desktop unexpected listener is flagged and not treated as healthy', () => {
  const result = parseSnapshot(fixture.replace('desktop-reserved 8203: NO_LISTENER_OBSERVED','desktop-reserved 8203: UNEXPECTED_LISTENER_REVIEW_REQUIRED'));
  assert.equal(result.listeners.find(x => x.service === 'desktop-reserved').state,'UNEXPECTED_LISTENER_REVIEW_REQUIRED');
  assert.throws(() => parseSnapshot(fixture.replace('desktop-reserved 8203: NO_LISTENER_OBSERVED','desktop-reserved 8203: LISTENER_PRESENT')));
});
