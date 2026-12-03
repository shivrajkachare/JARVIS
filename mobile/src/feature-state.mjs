// Local synthetic data only. No native APIs, network, credentials or storage.
export const DESKTOP_ACTIONS = Object.freeze(['Launch Notepad', 'Create folder', 'Create empty text file', 'Capture primary screen']);
export function initialFeatures() {
  return { memory: 'Sample preference: use concise explanations.', voice: 0,
    desktop: { action: DESKTOP_ACTIONS[0], status: 'PENDING' },
    jobs: [{ id: 1, role: 'Java Developer', stage: 'DISCOVERED' }, { id: 2, role: 'Backend Developer', stage: 'DISCOVERED' }] };
}
export function updateFeatures(state, event) {
  switch (event?.type) {
    case 'memory-save': {
      if (typeof event.text !== 'string' || !event.text.trim() || event.text.length > 512) return state;
      return { ...state, memory: event.text.trim() };
    }
    case 'memory-delete': return { ...state, memory: null };
    case 'voice-next': return state.voice < 3 ? { ...state, voice: state.voice + 1 } : state;
    case 'voice-reset': return { ...state, voice: 0 };
    case 'desktop-select': return DESKTOP_ACTIONS.includes(event.action) ? { ...state, desktop: { action: event.action, status: 'PENDING' } } : state;
    case 'desktop-decide': return state.desktop.status === 'PENDING' && ['APPROVED', 'REJECTED'].includes(event.decision)
      ? { ...state, desktop: { ...state.desktop, status: event.decision } } : state;
    case 'desktop-simulate': return state.desktop.status === 'APPROVED' ? { ...state, desktop: { ...state.desktop, status: 'SIMULATED' } } : state;
    case 'job-shortlist': return { ...state, jobs: state.jobs.map(job => job.id === event.id && job.stage === 'DISCOVERED' ? { ...job, stage: 'SHORTLISTED' } : job) };
    case 'reset': return initialFeatures();
    default: return state;
  }
}
