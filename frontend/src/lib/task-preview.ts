// Local view model. Only the nested task view mirrors the Java Task v1 response.
type TaskState = "PENDING" | "APPROVED" | "REJECTED" | "REVOKED" | "EXPIRED" | "CANCELLED";
export type TaskAction = { operation: string; target: string; parametersDigest: string };
type TaskView = {
  id: string;
  revision: { number: number; action: TaskAction; expiresAt: string };
  state: TaskState;
  approvalExpiresAt: string | null;
};
export type PreviewTask = {
  title: string;
  view: TaskView;
  schedule?: { recurrence: "Once" | "Daily"; dueAt: string; zone: string };
  history: { at: string; label: string }[];
  execution: { at: string; state: "QUEUED" | "CLAIMED" | "SUCCEEDED" | "FAILED" | "REFUSED" | "UNCERTAIN" | "EXPIRED" }[];
};
export type PreviewTemplate = { label: string; action: TaskAction };
export type PreviewState = { tasks: PreviewTask[]; notice?: string; error?: string };
type Command =
  | { type: "create"; id: string; title: string; action: TaskAction; expiresAt: string; now: number }
  | { type: "decide"; id: string; revision: number; decision: "APPROVE" | "REJECT"; now: number };

export function effectiveState({ view }: PreviewTask, now: number): TaskState {
  if (view.state !== "PENDING" && view.state !== "APPROVED") return view.state;
  if (!(Date.parse(view.revision.expiresAt) > now)) return "EXPIRED";
  if (view.state === "APPROVED" && !(Date.parse(view.approvalExpiresAt ?? "") > now)) return "EXPIRED";
  return view.state;
}

export function updatePreview({ tasks }: PreviewState, command: Command): PreviewState {
  const at = new Date(command.now).toISOString();
  if (command.type === "create") {
    const title = command.title.trim();
    if (!title || title.length > 80 || !(Date.parse(command.expiresAt) > command.now)) {
      return { tasks, error: "Enter a task name of up to 80 characters and a future deadline." };
    }
    if (tasks.some(task => task.view.id === command.id)) return { tasks, error: "This fixture task already exists." };
    const task: PreviewTask = {
      title,
      view: { id: command.id, revision: { number: 1, action: command.action, expiresAt: command.expiresAt },
        state: "PENDING", approvalExpiresAt: null },
      history: [{ at, label: "Created for review" }], execution: [],
    };
    return { tasks: [task, ...tasks], notice: `Created “${title}” for fixture review.` };
  }

  const task = tasks.find(item => item.view.id === command.id);
  if (!task || task.view.revision.number !== command.revision || effectiveState(task, command.now) !== "PENDING") {
    return { tasks, error: "This revision is no longer pending. Review the current task." };
  }
  if (command.decision !== "APPROVE" && command.decision !== "REJECT") {
    return { tasks, error: "Choose a valid fixture decision." };
  }
  const approved = command.decision === "APPROVE";
  const label = approved ? "Approved" : "Rejected";
  const updated: PreviewTask = {
    ...task,
    view: { ...task.view, state: approved ? "APPROVED" : "REJECTED",
      approvalExpiresAt: approved ? task.view.revision.expiresAt : null },
    history: [...task.history, { at, label }],
  };
  return { tasks: tasks.map(item => item === task ? updated : item), notice: `${label} “${task.title}” in this preview.` };
}
