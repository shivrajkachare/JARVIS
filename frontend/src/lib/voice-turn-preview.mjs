// Synthetic fixture only. No inference, network request or user-data persistence.
export const SAMPLE_TRANSCRIPT = "Hello Jarvis, how are you?";
export const SAMPLE_REPLY = "Hello. I am Jarvis. This is a simulated voice response.";
export function advanceVoicePreview(stage, action) {
  if (action === "reset") return "idle";
  if (stage === "idle" && action === "transcribe") return "transcribed";
  if (stage === "transcribed" && action === "send") return "answered";
  if (stage === "answered" && action === "speak") return "audio";
  return stage;
}
