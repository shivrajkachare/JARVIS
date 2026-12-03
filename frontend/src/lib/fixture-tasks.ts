import type { PreviewTask, PreviewTemplate } from "./task-preview";

// Synthetic parameter-free actions. The digest is SHA-256 of the literal {}.
const parametersDigest = "44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a";
export const templates: PreviewTemplate[] = [
  { label: "Prepare a reading list", action: { operation: "fixture.reading_list",
    target: "c9642551-904f-4859-b48b-84b313e0c501", parametersDigest } },
  { label: "Summarize a sample notebook", action: { operation: "fixture.notebook_summary",
    target: "c9642551-904f-4859-b48b-84b313e0c502", parametersDigest } },
];

export function fixtureTasks(now: number): PreviewTask[] {
  const time = (hours: number) => new Date(now + hours * 3_600_000).toISOString();
  return [
    { title: "Weekend reading list", view: { id: "d6076ea1-b570-4adc-8403-35f409e33a01",
      revision: { number: 1, action: templates[0].action, expiresAt: time(24) },
      state: "PENDING", approvalExpiresAt: null },
      history: [{ at: time(-1), label: "Created for review" }], execution: [] },
    { title: "Daily notebook summary", view: { id: "d6076ea1-b570-4adc-8403-35f409e33a02",
      revision: { number: 1, action: templates[1].action, expiresAt: time(48) },
      state: "APPROVED", approvalExpiresAt: time(36) },
      schedule: { recurrence: "Daily", dueAt: time(20), zone: "UTC" },
      history: [{ at: time(-8), label: "Created for review" }, { at: time(-6), label: "Approved" }],
      execution: [{ at: time(-4), state: "QUEUED" }, { at: time(-4 + 1 / 60), state: "CLAIMED" },
        { at: time(-4 + 2 / 60), state: "SUCCEEDED" }] },
  ];
}
