// Synthetic choices only. No OS, network, persistence or authorization operations.
export const samples = Object.freeze([
  Object.freeze({ id: "notepad", label: "Launch Notepad", target: "Sample Notepad application" }),
  Object.freeze({ id: "folder", label: "Create folder", target: "sample-folder (fictional workspace)" }),
  Object.freeze({ id: "file", label: "Create empty text file", target: "sample.txt (fictional workspace)" }),
  Object.freeze({ id: "screen", label: "Capture primary screen", target: "Sample screen (no image captured)" }),
]);

export function updateDesktopPreview(state, action) {
  if (action.type === "reset") return { stage: "idle", sample: null };
  if (action.type === "review" && state.stage === "idle" && samples.some(item => item.id === action.id)) {
    return { stage: "review", sample: action.id };
  }
  if (state.stage === "review" && action.type === "approve") return { ...state, stage: "approved" };
  if (state.stage === "review" && action.type === "reject") return { ...state, stage: "rejected" };
  if (state.stage === "approved" && action.type === "simulate") return { ...state, stage: "simulated" };
  return state;
}
