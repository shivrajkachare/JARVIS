"use client";

import { useState, type ReactNode } from "react";

const sections = ["Chat", "Tasks", "Memory"] as const;
type Section = typeof sections[number];

export default function WorkspaceNavigation({ chat, tasks, memory }: { chat: ReactNode; tasks?: ReactNode; memory?: ReactNode }) {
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
  </div>;
}
