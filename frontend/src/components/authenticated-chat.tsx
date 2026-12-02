"use client";

import { useEffect, useRef, useState, type FormEvent } from "react";
import type { AssistantMessage, Conversation, ConversationPage, TurnReceipt } from "@/types/assistant";

const base = "/api/v1/conversations";
type MessagePage = { items: AssistantMessage[]; nextCursor: string | null };
class Rejected extends Error {
  constructor(readonly status: number) { super("JARVIS request failed."); }
}

async function call<T>(path: string, init?: RequestInit): Promise<T> {
  const result = await fetch(path, { ...init, credentials: "same-origin", cache: "no-store" });
  if (!result.ok) throw new Rejected(result.status);
  return result.status === 204 ? undefined as T : result.json();
}

export default function AuthenticatedChat() {
  const [csrf, setCsrf] = useState("");
  const [needsLogin, setNeedsLogin] = useState(false);
  const [busy, setBusy] = useState(true);
  const [error, setError] = useState("");
  const [conversations, setConversations] = useState<Conversation[]>([]);
  const [conversationCursor, setConversationCursor] = useState<string | null>(null);
  const [active, setActive] = useState("");
  const [messages, setMessages] = useState<AssistantMessage[]>([]);
  const [cursor, setCursor] = useState<string | null>(null);
  const [draft, setDraft] = useState("");
  const [retryMessage, setRetryMessage] = useState(false);
  const [generation, setGeneration] = useState("");
  const running = useRef(false);
  const createKey = useRef<string | null>(null);
  const messageKey = useRef<string | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    const init = { signal: controller.signal };
    async function load() {
      try {
        const state = await call<{ csrfToken: string }>("/api/auth/session", init);
        const page = await call<ConversationPage>(base, init);
        if (controller.signal.aborted) return;
        setConversations(page.items);
        setConversationCursor(page.nextCursor);
        setCsrf(state.csrfToken);
      } catch (error) {
        if (controller.signal.aborted) return;
        if (error instanceof Rejected && error.status === 401) setNeedsLogin(true);
        else setError("The conversation service is unavailable.");
      } finally {
        if (!controller.signal.aborted) setBusy(false);
      }
    }
    void load();
    return () => controller.abort();
  }, []);

  async function run(action: () => Promise<void>, failure = "The request failed. Try again.") {
    if (running.current) return;
    running.current = true;
    setBusy(true);
    setError("");
    try {
      await action();
    } catch (error) {
      if (error instanceof Rejected && error.status === 401) {
        setCsrf("");
        setConversations([]);
        setMessages([]);
        setDraft("");
        setNeedsLogin(true);
        setError("Your session expired. Sign in again.");
      } else {
        setError(error instanceof Rejected && error.status === 403 ? "You do not have access to this operation." : failure);
      }
    } finally {
      running.current = false;
      setBusy(false);
    }
  }

  function createConversation() {
    void run(async () => {
      createKey.current ??= crypto.randomUUID();
      const conversation = await call<Conversation>(base, {
        method: "POST", headers: { "X-CSRF-Token": csrf, "Idempotency-Key": createKey.current },
      });
      createKey.current = null;
      setConversations(items => [conversation, ...items.filter(item => item.id !== conversation.id)]);
      setActive(conversation.id);
      setMessages([]);
      setCursor(null);
    });
  }

  function readHistory(id: string, next?: string) {
    void run(async () => {
      const page = await call<MessagePage>(base + "/" + id + "/messages" + (next ? "?cursor=" + encodeURIComponent(next) : ""));
      setActive(id);
      setMessages(items => {
        const combined = next ? [...items, ...page.items] : page.items;
        return [...new Map(combined.map(item => [item.id, item])).values()].sort((a, b) => a.position - b.position);
      });
      setCursor(page.nextCursor);
    });
  }

  function send(event: FormEvent) {
    event.preventDefault();
    if (!active || !draft.trim()) return;
    void run(async () => {
      messageKey.current ??= crypto.randomUUID();
      setRetryMessage(true);
      setGeneration("");
      const turn = await call<TurnReceipt>(base + "/" + active + "/messages", {
        method: "POST", headers: { "Content-Type": "application/json", "X-CSRF-Token": csrf, "Idempotency-Key": messageKey.current },
        body: JSON.stringify({ text: draft }),
      });
      const received = turn.reply ? [turn.user, turn.reply] : [turn.user];
      setMessages(items => [...new Map([...items, ...received].map(item => [item.id, item])).values()]
        .sort((a, b) => a.position - b.position));
      if (turn.generationState === "pending" || turn.generationState === "uncertain") {
        setGeneration(turn.generationState === "pending" ? "Your message is saved. The reply is pending."
          : "Your message is saved. The reply could not be confirmed.");
        return;
      }
      if (turn.generationState === "failed") setGeneration("Your message is saved. A reply is unavailable.");
      messageKey.current = null;
      setRetryMessage(false);
      setDraft("");
    }, "Message delivery could not be confirmed. Retry to check the same submission.");
  }

  async function logout() {
    await run(async () => {
      try {
        await call("/api/auth/logout", { method: "POST", headers: { "X-CSRF-Token": csrf } });
      } finally {
        setCsrf("");
        setConversations([]);
        setMessages([]);
        setDraft("");
        setNeedsLogin(true);
      }
    }, "Sign-out could not be confirmed.");
  }

  return <main className="chat-panel" style={{ marginLeft: 0 }}>
    <header className="topbar"><h1>JARVIS</h1>
      {csrf && <button type="button" disabled={busy} onClick={() => void logout()}>Sign out</button>}
    </header>
    <section className="conversation-content" aria-label="Authenticated chat" aria-busy={busy}>
      {busy && <p role="status">Loading...</p>}
      {error && <p role="alert">{error}</p>}
      {csrf && generation && <p role="status">{generation}</p>}
      {needsLogin && <form action="/api/auth/login" method="post"><button type="submit">Sign in with JARVIS Identity</button></form>}
      {csrf && <>
        <nav aria-label="Conversations">
          <button type="button" disabled={busy || retryMessage} onClick={createConversation}>New conversation</button>
          <ul>{conversations.map(item => <li key={item.id}><button type="button"
            aria-current={item.id === active ? "true" : undefined} disabled={busy || retryMessage}
            onClick={() => readHistory(item.id)}>Conversation from {new Date(item.createdAt).toLocaleString()}</button></li>)}</ul>
          {conversationCursor && <button type="button" disabled={busy} onClick={() => {
            void run(async () => {
              const page = await call<ConversationPage>(base + "?cursor=" + encodeURIComponent(conversationCursor));
              setConversations(items => [...new Map([...items, ...page.items].map(item => [item.id, item])).values()]);
              setConversationCursor(page.nextCursor);
            });
          }}>Load more conversations</button>}
        </nav>
        {active && <>
          <ol aria-label="Messages" aria-live="polite">{messages.map(message => <li key={message.id} className="message-body">
            <strong>{message.role === "USER" ? "You" : "JARVIS"}</strong><p>{message.text}</p>
          </li>)}</ol>
          {cursor && <button type="button" disabled={busy} onClick={() => readHistory(active, cursor)}>Load more messages</button>}
          <form className="composer" onSubmit={send}>
            <label htmlFor="backend-message">Message</label>
            <textarea id="backend-message" value={draft} disabled={busy || retryMessage}
              onChange={event => setDraft(event.target.value)} maxLength={4000} />
            <button type="submit" disabled={busy || !draft.trim()}>{retryMessage ? "Check submission and reply" : "Send message"}</button>
          </form>
        </>}
      </>}
    </section>
  </main>;
}
