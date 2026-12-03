export type PreviewStage = "idle" | "transcribed" | "answered" | "audio";
export type PreviewAction = "reset" | "transcribe" | "send" | "speak";
export const SAMPLE_TRANSCRIPT: string;
export const SAMPLE_REPLY: string;
export function advanceVoicePreview(stage: PreviewStage, action: PreviewAction): PreviewStage;
