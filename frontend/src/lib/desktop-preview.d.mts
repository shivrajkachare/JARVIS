export type SampleId = "notepad" | "folder" | "file" | "screen";
export type PreviewState = { stage: "idle" | "review" | "approved" | "rejected" | "simulated"; sample: SampleId | null };
export type PreviewAction = { type: "review"; id: SampleId } | { type: "reset" | "approve" | "reject" | "simulate" };
export const samples: readonly Readonly<{ id: SampleId; label: string; target: string }>[];
export function updateDesktopPreview(state: PreviewState, action: PreviewAction): PreviewState;
