export type MessageRole = "USER" | "ASSISTANT";

export interface AssistantMessage {
  id: string;
  position: number;
  role: MessageRole;
  text: string;
  createdAt: string;
}

export interface Conversation {
  id: string;
  status: "ACTIVE" | "ARCHIVED";
  revision: number;
  createdAt: string;
  updatedAt: string;
}

export interface SubmitMessageRequest { text: string }

export interface ConversationPage {
  items: Conversation[];
  nextCursor: string | null;
}

export interface ProblemDetails {
  type: string;
  title: string;
  status: number;
  code: string;
  detail: string;
  requestId: string;
}

export interface TurnReceipt {
  user: AssistantMessage;
  generationState: "completed" | "pending" | "failed" | "uncertain";
  reply: AssistantMessage | null;
}
