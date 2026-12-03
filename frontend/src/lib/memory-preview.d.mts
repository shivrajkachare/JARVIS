export type PreviewMemory = { id: string; revision: number; text: string };
export type MemoryPreviewState = { items: PreviewMemory[]; notice?: string; error?: string };
export type MemoryPreviewCommand =
  | { type: "edit"; id: string; revision: number; text: string }
  | { type: "delete"; id: string; revision: number };
export function fixtureMemories(): PreviewMemory[];
export function updateMemoryPreview(state: MemoryPreviewState, command: MemoryPreviewCommand): MemoryPreviewState;
