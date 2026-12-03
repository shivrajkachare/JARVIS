// Synthetic mobile preview. No network, storage, permissions or real effects.
export const SECTIONS = Object.freeze(['Chat', 'Tasks', 'Memory', 'Voice', 'Desktop', 'Jobs', 'Settings']);
const TASKS = Object.freeze(['Review sample reminder', 'Review sample desktop action']);
export function initialPreview() {
  return { section: 'Chat', messages: [], tasks: TASKS.map((title, index) => ({ id: index + 1, title, state: 'PENDING' })) };
}
export function updatePreview(state, action) {
  switch (action?.type) {
    case 'navigate':
      return SECTIONS.includes(action.section) ? { ...state, section: action.section } : state;
    case 'send': {
      if (state.section !== 'Chat' || typeof action.text !== 'string' || action.text.length > 4000 || state.messages.length >= 100) return state;
      const text = action.text.trim();
      if (!text) return state;
      return { ...state, messages: [...state.messages, { role: 'user', text },
        { role: 'assistant', text: 'Fixture response: Your sample message was received. No AI request was sent.' }] };
    }
    case 'decide': {
      if (state.section !== 'Tasks' || !['APPROVED', 'REJECTED'].includes(action.decision)) return state;
      if (!state.tasks.some(task => task.id === action.id && task.state === 'PENDING')) return state;
      return { ...state, tasks: state.tasks.map(task => task.id === action.id ? { ...task, state: action.decision } : task) };
    }
    case 'reset':
      return initialPreview();
    default:
      return state;
  }
}
