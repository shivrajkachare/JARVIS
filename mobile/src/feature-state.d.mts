export type Features = {
  memory: string | null;
  voice: number;
  desktop: { action: string; status: 'PENDING' | 'APPROVED' | 'REJECTED' | 'SIMULATED' };
  jobs: { id: number; role: string; stage: 'DISCOVERED' | 'SHORTLISTED' }[];
};
export type FeatureEvent = { type: 'memory-save'; text: string } | { type: 'memory-delete' } |
  { type: 'voice-next' | 'voice-reset' | 'desktop-simulate' | 'reset' } |
  { type: 'desktop-select'; action: string } | { type: 'desktop-decide'; decision: 'APPROVED' | 'REJECTED' } |
  { type: 'job-shortlist'; id: number };
export const DESKTOP_ACTIONS: readonly string[];
export function initialFeatures(): Features;
export function updateFeatures(state: Features, event: FeatureEvent): Features;
