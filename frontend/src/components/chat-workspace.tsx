"use client";

import { useEffect, useRef, useState, type FormEvent, type KeyboardEvent } from "react";
import { createId, fixtureReply } from "@/lib/assistant-api.mjs";
import type { ChatMessage, ConversationViewModel } from "@/types/chat-ui";

type Mode = "fixture" | "backend" | "disabled";

function newConversation(): ConversationViewModel {
  const now = new Date().toISOString();
  return { id: createId(), title: "New conversation", createdAt: now, updatedAt: now, messages: [] };
}

export default function ChatWorkspace({ mode, seed = [] }: { mode: Mode; seed?: ConversationViewModel[] }) {
  const [conversations, setConversations] = useState<ConversationViewModel[]>(mode === "fixture" ? seed : []);
  const [activeId, setActiveId] = useState<string | null>(mode === "fixture" ? seed[0]?.id ?? null : null);
  const [draft, setDraft] = useState("");
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState("");
  const [sidebarOpen, setSidebarOpen] = useState(false);
  const [showNotice, setShowNotice] = useState(true);
  const menuButton = useRef<HTMLButtonElement>(null);
  const closeButton = useRef<HTMLButtonElement>(null);
  const messageEnd = useRef<HTMLDivElement>(null);
  const active = conversations.find((conversation) => conversation.id === activeId) ?? null;

  useEffect(() => { void messageEnd.current?.scrollIntoView({ behavior: window.matchMedia("(prefers-reduced-motion: reduce)").matches ? "instant" : "smooth", block: "end" }); }, [active?.messages.length, loading]);

  useEffect(() => {
    if (sidebarOpen) closeButton.current?.focus();
  }, [sidebarOpen]);

  function closeSidebar() {
    setSidebarOpen(false);
    menuButton.current?.focus();
  }

  function startConversation() {
    if (mode !== "fixture") { setError("Authenticated conversation access is not configured."); return; }
    const conversation = newConversation();
    setConversations((current) => [conversation, ...current]);
    setActiveId(conversation.id);
    setDraft("");
    setError("");
    closeSidebar();
  }

  async function sendMessage(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const text = draft.trim();
    if (!text || loading) return;
    if (mode !== "fixture") { setError("Authenticated conversation access is not configured."); return; }
    const conversation = active ?? newConversation();
    const now = new Date().toISOString();
    const userMessage: ChatMessage = { id: createId(), role: "user", text, createdAt: now };
    const withUser = { ...conversation, title: conversation.messages.length === 0 ? text.slice(0, 42) : conversation.title, updatedAt: now, messages: [...conversation.messages, userMessage] };
    setConversations((current) => [withUser, ...current.filter((item) => item.id !== conversation.id)]);
    setActiveId(conversation.id);
    setDraft("");
    setLoading(true);
    setError("");
    try {
      await new Promise((resolve) => window.setTimeout(resolve, 500));
      const reply: ChatMessage = { id: createId(), role: "assistant", text: fixtureReply(text), createdAt: new Date().toISOString() };
      setConversations((current) => current.map((item) => item.id === conversation.id ? { ...item, updatedAt: reply.createdAt, messages: [...item.messages, reply] } : item));
    } catch {
      setError("The preview could not complete this response. Please try again.");
    } finally {
      setLoading(false);
    }
  }

  function handleComposerKey(event: KeyboardEvent<HTMLTextAreaElement>) {
    if (event.key === "Enter" && !event.shiftKey && !event.nativeEvent.isComposing) {
      event.preventDefault();
      event.currentTarget.form?.requestSubmit();
    }
  }

  return (
    <main className="workspace" onKeyDown={(event) => { if (sidebarOpen && event.key === "Escape") closeSidebar(); }}>
      <aside id="conversation-sidebar" className={`sidebar ${sidebarOpen ? "sidebar-open" : ""}`} aria-label="Conversation sidebar">
        <div className="brand-row">
          <div className="brand-mark" aria-hidden="true"><span /></div>
          <span className="brand-name">JARVIS</span>
          <button className="icon-button sidebar-close" type="button" aria-label="Close sidebar" ref={closeButton} onClick={closeSidebar}>×</button>
        </div>
        <button className="new-chat" type="button" onClick={startConversation} disabled={mode !== "fixture"}>
          <span aria-hidden="true" className="plus">＋</span><span>New conversation</span>
        </button>
        <div className="history-heading"><span>YOUR SPACE</span><span className="history-count">{conversations.length.toString().padStart(2, "0")}</span></div>
        <nav className="conversation-nav" aria-label="Conversation history">
          {conversations.map((conversation, index) => (
            <button key={conversation.id} type="button" className={`history-item ${activeId === conversation.id ? "history-active" : ""}`} aria-current={activeId === conversation.id ? "page" : undefined} onClick={() => { setActiveId(conversation.id); closeSidebar(); setError(""); }}>
              <span className={`history-dot dot-${index % 3}`} aria-hidden="true" />
              <span className="history-title">{conversation.title}</span>
              <span className="history-time">{index === 0 ? "Now" : index === 1 ? "1d" : "3d"}</span>
            </button>
          ))}
        </nav>
        <div className="sidebar-bottom">
          <div className="profile-card">
            <div className="avatar avatar-user">J</div>
            <div className="profile-copy"><strong>Personal workspace</strong><span>Local preview</span></div>
            <span className="profile-menu" aria-hidden="true">···</span>
          </div>
        </div>
      </aside>

      {sidebarOpen && <button className="sidebar-scrim" type="button" aria-label="Close navigation" tabIndex={-1} onClick={closeSidebar} />}

      <section className="chat-panel" aria-label="Chat">
        <header className="topbar">
          <div className="topbar-left">
            <button className="icon-button mobile-menu" type="button" aria-label="Open navigation" aria-expanded={sidebarOpen} aria-controls="conversation-sidebar" ref={menuButton} onClick={() => setSidebarOpen(true)}><span className="menu-lines" /></button>
            <div className="assistant-presence"><span className="presence-orb" aria-hidden="true"><i /></span><div><strong>JARVIS</strong><span>Personal assistant</span></div></div>
            <span className="topbar-divider" />
            <span className="topbar-context">{active?.title ?? "New conversation"}</span>
          </div>
          <div className="topbar-right">
            <span className={`mode-pill ${mode === "fixture" ? "mode-fixture" : "mode-offline"}`}><span />{mode === "fixture" ? "FIXTURE MODE" : mode === "backend" ? "BACKEND OFFLINE" : "DISABLED"}</span>
          </div>
        </header>

        {mode === "fixture" && showNotice && <div className="fixture-notice" role="status"><span className="notice-icon" aria-hidden="true">✳</span><span><strong>Preview environment</strong><span>Responses are simulated. Your messages stay in this browser session.</span></span><button type="button" aria-label="Dismiss preview information" onClick={() => setShowNotice(false)}>×</button></div>}
        {mode !== "fixture" && <div className="fixture-notice notice-warning" role="status"><span className="notice-icon" aria-hidden="true">!</span><span><strong>Conversation service unavailable</strong><span>Authenticated backend access is not configured. No messages will be sent.</span></span></div>}

        <div className="messages-scroll" aria-live="polite" aria-relevant="additions text">
          <div className="conversation-content">
            {!active || active.messages.length === 0 ? (
              <div className="empty-state">
                <div className="empty-orb" aria-hidden="true"><span /></div>
                <div className="eyebrow">A LITTLE SPACE TO THINK</div>
                <h1>Where should we<br /><em>begin?</em></h1>
                <p>Ask a question, explore an idea, or simply get something off your mind.</p>
                {mode === "fixture" && <div className="suggestion-list" aria-label="Example prompts">
                  {["Help me find some clarity", "Turn a thought into a plan", "What am I overlooking?"].map((prompt) => <button type="button" key={prompt} onClick={() => setDraft(prompt)}>{prompt}<span aria-hidden="true">↗</span></button>)}
                </div>}
              </div>
            ) : (
              <div className="message-list">
                <div className="day-divider"><span />TODAY<span /></div>
                {active.messages.map((message) => <article className={`message message-${message.role}`} key={message.id}>
                  {message.role === "assistant" ? <div className="avatar avatar-assistant" aria-label="JARVIS"><span /></div> : <div className="avatar avatar-user" aria-label="You">Y</div>}
                  <div className="message-body"><div className="message-meta"><strong>{message.role === "assistant" ? "JARVIS" : "You"}</strong><time dateTime={message.createdAt}>{new Date(message.createdAt).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })}</time>{message.text.startsWith("Fixture response:") && <span className="message-fixture-tag">SAMPLE</span>}</div><p>{message.text}</p></div>
                </article>)}
                {loading && <article className="message message-assistant"><div className="avatar avatar-assistant" aria-hidden="true"><span /></div><div className="message-body"><div className="message-meta"><strong>JARVIS</strong><span className="thinking-label">Thinking</span></div><div className="thinking-dots" aria-label="Generating fixture response"><i /><i /><i /></div></div></article>}
                <div ref={messageEnd} />
              </div>
            )}
          </div>
        </div>

        {error && <div className="error-banner" role="alert"><span>{error}</span><button type="button" onClick={() => setError("")}>Dismiss</button></div>}
        <div className="composer-wrap">
          <form className="composer" onSubmit={sendMessage}>
            <textarea aria-label="Message JARVIS" placeholder={mode === "fixture" ? "Message JARVIS…" : "Messaging is unavailable"} value={draft} onChange={(event) => setDraft(event.target.value.slice(0, 4000))} onKeyDown={handleComposerKey} maxLength={4000} rows={1} disabled={mode !== "fixture" || loading} />
            <div className="composer-footer"><span className="composer-hint"><kbd>↵</kbd> to send <span className="hint-separator">·</span> <kbd>⇧ ↵</kbd> for new line</span><span className="composer-actions"><span className="char-count">{draft.length > 0 ? `${draft.length} / 4,000` : ""}</span><button className="send-button" type="submit" aria-label="Send message" disabled={!draft.trim() || loading || mode !== "fixture"}><span aria-hidden="true">↑</span></button></span></div>
          </form>
          <p className="composer-disclaimer">JARVIS can make mistakes. Think of this as a conversation, not a source of truth.</p>
        </div>
      </section>
    </main>
  );
}
