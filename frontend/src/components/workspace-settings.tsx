import ObservabilityPreview from "./observability-preview";

const services = ["Identity and Security", "Assistant and Conversation", "Task and Automation",
  "AI Intelligence", "Voice Processing", "Desktop Automation", "PostgreSQL", "Apache Kafka"];

export default function WorkspaceSettings({ mode }: { mode: "fixture" | "backend" | "disabled" }) {
  return <main className="feature-page">
    <header className="feature-heading"><h1>Settings</h1></header>
    <p className="feature-intro">Configuration overview. This page does not probe services or change configuration.</p>
    <section className="preview-card">
      <h2>Workspace mode</h2><p>{mode === "fixture" ? "Local fixture preview" :
        mode === "backend" ? "Backend mode configured; connectivity not verified here" : "Disabled"}</p>
      <p>Real desktop actions require Java authorization. Voice previews use temporary browser audio and simulated responses.</p>
    </section>
    <ObservabilityPreview />
    <h2 style={{ marginTop: 24, marginBottom: 12 }}>Service status</h2>
    <ul className="task-list">{services.map(service => <li key={service} className="preview-card">
      <strong>{service}</strong><p>{mode === "fixture" ? "Not used by this preview; live health not checked" : "Live health not checked"}</p>
    </li>)}</ul>
  </main>;
}
