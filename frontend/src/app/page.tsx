import ChatWorkspace from "@/components/chat-workspace";
import { resolveMode } from "@/lib/assistant-api.mjs";

export const dynamic = "force-dynamic";

export default async function Home() {
  const mode = resolveMode(process.env.JARVIS_FRONTEND_MODE, process.env.NODE_ENV);
  const seed = mode === "fixture" ? (await import("@/lib/fixture-conversations")).fixtureConversations : undefined;
  return <ChatWorkspace mode={mode} seed={seed} />;
}
