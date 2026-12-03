"use client";

import { useState, type ReactNode } from "react";

import WorkspaceSettings from "@/components/workspace-settings";

const sections = ["Chat", "Tasks", "Memory", "Voice", "Desktop", "Settings"] as const;
type Section = typeof sections[number];

export default function WorkspaceNavigation({ chat, tasks, memory, voice, desktop, mode }: {
  chat: ReactNode; tasks?: ReactNode; memory?: ReactNode; voice?: ReactNode; desktop?: ReactNode;
  mode: "fixture" | "backend" | "disabled";
}) {
  const [active, setActive] = useState<Section>("Chat");
  const [openedTasks, setOpenedTasks] = useState(false);
  const [openedMemory, setOpenedMemory] = useState(false);

  return <div className="web-workspace">
    <nav className="workspace-nav" aria-label="Workspace">
      {sections.map(section => <button key={section} type="button" aria-current={section === active ? "page" : undefined}
        onClick={() => {
          if (section === "Tasks") setOpenedTasks(true);
          if (section === "Memory") setOpenedMemory(true);
          setActive(section);
        }}>{section}</button>)}
    </nav>
    <div hidden={active !== "Chat"}>{chat}</div>
    <div hidden={active !== "Tasks"}>{openedTasks && (tasks ?? <main className="feature-page">
      <h1>Tasks</h1><p className="feature-intro">Authenticated task access is unavailable. Task creation, decisions and history require the protected Task service.</p>
    </main>)}</div>
    <div hidden={active !== "Memory"}>{openedMemory && (memory ?? <main className="feature-page"><h1>Memory</h1>
      <p className="feature-intro">Memory management is unavailable. A protected service for viewing and managing saved memories is required.</p>
    </main>)}</div>
    {active === "Voice" && (voice ?? <main className="feature-page"><h1>Voice</h1>
      <p className="feature-intro">Authenticated voice processing is not available.</p></main>)}
    {active === "Desktop" && (desktop ?? <main className="feature-page"><h1>Desktop</h1>
      <p className="feature-intro">Protected desktop execution is not available.</p></main>)}
    {active === "Settings" && <WorkspaceSettings mode={mode} />}
  </div>;
}
