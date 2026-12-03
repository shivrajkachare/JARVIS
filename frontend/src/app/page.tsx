import AuthenticatedChat from "@/components/authenticated-chat";
import ChatWorkspace from "@/components/chat-workspace";
import WorkspaceNavigation from "@/components/workspace-navigation";
import { resolveMode } from "@/lib/assistant-api.mjs";

export const dynamic = "force-dynamic";

export default async function Home() {
  const mode = resolveMode(process.env.JARVIS_FRONTEND_MODE, process.env.NODE_ENV);
  if (mode === "fixture" && process.env.NODE_ENV !== "production") {
    const { fixtureConversations } = await import("@/lib/fixture-conversations");
    const { fixtureTasks, templates } = await import("@/lib/fixture-tasks");
    const { default: TaskDashboard } = await import("@/components/task-dashboard");
    const { default: MemoryDashboard } = await import("@/components/memory-dashboard");
    const { default: VoicePreview } = await import("@/components/voice-preview");
    const { default: DesktopPreview } = await import("@/components/desktop-preview");
    const { default: JobsPreview } = await import("@/components/jobs-preview");
    // eslint-disable-next-line react-hooks/purity -- Intentional request-time clock on a force-dynamic server page.
    const now = Date.now();
    return <WorkspaceNavigation chat={<ChatWorkspace mode="fixture" seed={fixtureConversations} />}
      tasks={<TaskDashboard seed={fixtureTasks(now)} templates={templates} initialTime={now} />}
      memory={<MemoryDashboard />} voice={<VoicePreview />} desktop={<DesktopPreview />} jobs={<JobsPreview initialTime={now} />} mode={mode} />;
  }
  return <WorkspaceNavigation mode={mode} chat={mode === "backend" ? <AuthenticatedChat /> : <ChatWorkspace mode="disabled" />} />;
}
