export type MatchMode = "ROLE" | "SKILL" | "COMBINED";
export const defaultRoles: ReadonlyArray<readonly [string, number]> = [
  ["Java Developer", 1], ["Java Backend Developer", 1], ["Java Software Engineer", 1],
  ["Spring Boot Developer", 1], ["Backend Developer", 2], ["Backend Software Engineer", 2],
  ["Microservices Developer", 2], ["Full Stack Java Developer", 2], ["Software Engineer", 3], ["Application Developer", 3],
];
export type Role = readonly [string, number];
export function parseRoles(text: string): Role[] {
  const lines = text.split(/\r?\n/).map(s => s.trim()).filter(Boolean);
  if (!lines.length || lines.length > 80) throw Error("Enter 1–80 role titles with priorities.");
  const seen = new Set<string>();
  return lines.map(line => {
    const parts = line.split("|");
    const title = parts[0].trim().replace(/ +/g, " ");
    const priority = parts[1]?.trim();
    const key = title.toLowerCase();
    if (parts.length !== 2 || !title || title.length > 160 || /[\p{Cc}\p{Cf}\p{Cs}\p{Zl}\p{Zp}]/u.test(title) || !/^[123]$/.test(priority ?? "") || seen.has(key)) throw Error("Use unique titles in the format Role | 1, 2 or 3.");
    seen.add(key);
    return [title, Number(priority)] as const;
  });
}
export function rankJobs<T>(jobs: readonly T[], roles: readonly Role[], mode: MatchMode, prioritize: boolean,
  title: (job: T) => string, coverage: (job: T) => number) {
  const priorities = new Map(roles.map(([name, priority]) => [name.toLowerCase(), priority]));
  return jobs.map((job, index) => ({ job, index, priority: priorities.get(title(job).trim().replace(/ +/g, " ").toLowerCase()) ?? 4, coverage: coverage(job) }))
    .sort((a, b) => mode === "SKILL" ? b.coverage - a.coverage || a.priority - b.priority || a.index - b.index :
      a.priority - b.priority || ((mode === "COMBINED" || prioritize) ? b.coverage - a.coverage : 0) || a.index - b.index);
}
export type Employment = { start: string; end: string | null; relevant: boolean };
const dayMs = 86_400_000;
function epoch(day: string) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(day)) throw Error("Invalid calendar date.");
  const ms = Date.parse(day + "T00:00:00Z");
  if (!Number.isFinite(ms) || new Date(ms).toISOString().slice(0, 10) !== day) throw Error("Invalid calendar date.");
  return ms / dayMs;
}
export function experience(jobs: readonly Employment[], day: string) {
  const until = epoch(day);
  const ranges = jobs.map(job => {
    const start = epoch(job.start), end = job.end === null ? until : epoch(job.end);
    if (job.end !== null && end < start) throw Error("Employment ends before it begins.");
    return { start, end: Math.min(end, until), relevant: job.relevant };
  }).sort((a,b) => a.start-b.start);
  const sum = (relevant: boolean) => {
    let last = -Infinity, count = 0;
    for (const row of ranges) {
      if (relevant && !row.relevant) continue;
      const start = Math.max(row.start, last + 1);
      if (start <= row.end) { count += row.end - start + 1; last = row.end; }
    }
    return count;
  };
  return { totalDays: sum(false), relevantDays: sum(true) };
}
export const sampleEmployment = [
  { start: "2024-01-01", end: "2024-12-31", relevant: false },
  { start: "2024-10-01", end: null, relevant: true },
] as const;
export type Text = { headline: string; summary: string };
export const originalText: Text = { headline: "Sample Java Backend Developer", summary: "Sample backend developer with Java and SQL skills." };
export type Proposal = { day: string; previous: Text; proposed: Text; totalDays: number; relevantDays: number; state: "Pending" | "Approved" | "Rejected" | "Manually completed" | "No change" };
export function prepareProfile(history: readonly Proposal[], day: string): Proposal[] {
  const date = epoch(day);
  if (history.some(row => row.day === day)) return [...history];
  if (history.length && history[history.length-1].day > day) throw Error("Choose a date after the last sample proposal.");
  const exp = experience(sampleEmployment, day);
  const duration = `${exp.totalDays} days total; ${exp.relevantDays} days relevant.`;
  const variant = ((date % 3) + 3) % 3;
  const proposed = { headline: ["Sample Java Backend Developer", "Sample Java Backend Engineer", "Sample Backend Software Developer (Java)"][variant],
    summary: ["Sample backend developer with Java and SQL skills. ", "Sample Java and SQL skills for backend development. ", "Sample developer focused on backend work using Java and SQL. "][variant] + duration };
  const previous = [...history].reverse().find(row => row.state === "Manually completed")?.proposed ?? originalText;
  return [...history, { day, previous, proposed, ...exp, state: previous.headline === proposed.headline && previous.summary === proposed.summary ? "No change" : "Pending" }];
}
export function changeProfile(history: readonly Proposal[], day: string, next: "Approved" | "Rejected" | "Manually completed"): Proposal[] {
  const latest = history[history.length - 1];
  if (!latest || latest.day !== day || (latest.state === "Pending" ? next === "Manually completed" : latest.state !== "Approved" || next !== "Manually completed")) throw Error("Review the current sample proposal first.");
  return [...history.slice(0,-1), { ...latest, state: next }];
}
