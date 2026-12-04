export interface ObservabilitySnapshot {
  timestamp: string;
  availableMB: number | null;
  commitPercent: number | null;
  pagesInputPersec: number | null;
  cpuPercent: number | null;
  workspaceFreeMiB: number | null;
  listeners: { service: string; port: number; state: string }[];
}
export function parseSnapshot(input: string): ObservabilitySnapshot;
