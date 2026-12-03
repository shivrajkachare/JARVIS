export type Section = 'Chat' | 'Tasks' | 'Memory' | 'Voice' | 'Desktop' | 'Jobs' | 'Settings';
export type PreviewState = {
  section: Section;
  messages: { role: 'user' | 'assistant'; text: string }[];
  tasks: { id: number; title: string; state: 'PENDING' | 'APPROVED' | 'REJECTED' }[];
};
export type Action = { type: 'navigate'; section: Section } | { type: 'send'; text: string } |
  { type: 'decide'; id: number; decision: 'APPROVED' | 'REJECTED' } | { type: 'reset' };
export const SECTIONS: readonly Section[];
export function initialPreview(): PreviewState;
export function updatePreview(state: PreviewState, action: Action): PreviewState;
