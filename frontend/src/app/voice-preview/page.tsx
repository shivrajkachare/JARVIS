import { notFound } from "next/navigation";
import { resolveMode } from "@/lib/assistant-api.mjs";
import VoicePreview from "@/components/voice-preview";

export const dynamic = "force-dynamic";

export default function VoicePreviewPage() {
  if (process.env.NODE_ENV === "production" ||
      resolveMode(process.env.JARVIS_FRONTEND_MODE, process.env.NODE_ENV) !== "fixture") notFound();
  return <VoicePreview />;
}
