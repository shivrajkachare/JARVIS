import type { ConversationViewModel } from "@/types/chat-ui";

export const fixtureConversations: ConversationViewModel[] = [
  {
    id: "fixture-welcome",
    title: "A fresh perspective",
    createdAt: "2026-12-02T09:30:00.000Z",
    updatedAt: "2026-12-02T09:32:00.000Z",
    messages: [
      { id: "welcome-1", role: "assistant", text: "Good morning. I’m JARVIS, your personal workspace. What would you like to think through today?", createdAt: "2026-12-02T09:30:00.000Z" },
      { id: "welcome-2", role: "user", text: "Help me plan a calmer, more focused week.", createdAt: "2026-12-02T09:31:00.000Z" },
      { id: "welcome-3", role: "assistant", text: "Fixture response: Start by choosing one meaningful outcome for each day, then protect a little uninterrupted time for it. This preview uses synthetic responses; no AI provider is connected.", createdAt: "2026-12-02T09:32:00.000Z" },
    ],
  },
  {
    id: "fixture-notes",
    title: "Ideas for the weekend",
    createdAt: "2026-12-01T15:20:00.000Z",
    updatedAt: "2026-12-01T15:20:00.000Z",
    messages: [{ id: "notes-1", role: "assistant", text: "A quiet walk, a good book, and a little room for spontaneity. These are sample messages for the interface preview.", createdAt: "2026-12-01T15:20:00.000Z" }],
  },
  {
    id: "fixture-learning",
    title: "Learning something new",
    createdAt: "2026-11-29T11:05:00.000Z",
    updatedAt: "2026-11-29T11:05:00.000Z",
    messages: [{ id: "learning-1", role: "assistant", text: "Small, regular practice tends to beat an ambitious plan. Pick one skill and make the next step easy to begin.", createdAt: "2026-11-29T11:05:00.000Z" }],
  },
];
