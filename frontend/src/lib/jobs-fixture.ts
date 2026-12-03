export type Stage = "Discovered" | "Shortlisted" | "Preparing" | "Submission uncertain" | "Applied" | "Interview" | "Closed";
export const transitions: Record<Stage, Stage[]> = {
  Discovered: ["Shortlisted", "Closed"], Shortlisted: ["Preparing", "Closed"],
  Preparing: ["Applied", "Submission uncertain", "Closed"], "Submission uncertain": ["Applied", "Closed"],
  Applied: ["Interview", "Closed"], Interview: ["Closed"], Closed: [],
};
export type Listing = { employer: string; title: string; requisition: string; required: string; preferred: string; months: string };
export type Activity = "Response received" | "Interview scheduled" | "Follow-up due" | "Follow-up completed";
type Event = { label: Stage | Activity; at: number; due?: number; related?: number };
export type Job = { listing: Listing; stage: Stage; history: Event[] };
export type Action = { kind: "add"; listing: Listing; at: number } |
  { kind: "stage"; index: number; revision: number; stage: Stage; at: number; confirmed?: boolean } |
  { kind: "note"; index: number; revision: number; label: Activity; at: number; due?: number; related?: number };

export function skills(input: string): string[] {
  return [...new Set(input.toLowerCase().split(",").map(s => s.trim()).filter(Boolean))];
}

export function updateJobs(jobs: Job[], action: Action): Job[] {
  if (action.kind === "add") {
    const { employer, title, requisition, required, preferred, months } = action.listing;
    const clean = (v: string) => v.trim().replace(/\s+/g, " ");
    const listing = { employer: clean(employer), title: clean(title), requisition: requisition.trim().toLowerCase(), required, preferred, months };
    const req = skills(required), pref = skills(preferred);
    if (!listing.employer || !listing.title || listing.employer.length > 160 || listing.title.length > 160 ||
        !/^[a-z0-9][a-z0-9._-]{0,79}$/.test(listing.requisition)) throw Error("Enter an employer, a role and a valid requisition key.");
    if (req.length > 40 || pref.length > 40 || [...req, ...pref].some(s => !/^[a-z0-9][a-z0-9 .+#/-]{0,47}$/.test(s)) ||
        req.some(s => pref.includes(s))) throw Error("Use distinct required and preferred skills, separated by commas.");
    if (months !== "" && (!/^\d{1,3}$/.test(months) || Number(months) > 960)) throw Error("Enter experience in whole months from 0 to 960.");
    if (jobs.some(j => j.listing.employer.toLowerCase() === listing.employer.toLowerCase() && j.listing.requisition === listing.requisition))
      throw Error("This employer and requisition are already listed.");
    return [...jobs, { listing, stage: "Discovered", history: [{ label: "Discovered", at: action.at }] }];
  }
  const job = jobs[action.index];
  if (!job || job.history.length !== action.revision) throw Error("This opportunity has changed. Review its latest status.");
  let stage = job.stage;
  let event: Event;
  if (action.kind === "stage") {
    if (!transitions[stage].includes(action.stage)) throw Error("Unavailable status change.");
    if (stage === "Submission uncertain" && !action.confirmed) throw Error("Confirm the manual outcome before reconciliation.");
    stage = action.stage;
    event = { label: stage, at: action.at };
  } else {
    if (stage !== "Applied" && stage !== "Interview") throw Error("Record a manual application first.");
    const dated = action.label === "Interview scheduled" || action.label === "Follow-up due";
    if (dated && (!Number.isFinite(action.due) || action.due! <= action.at)) throw Error("Choose a future date and time.");
    if (action.label === "Follow-up completed" && !openFollowUps(job).some(item => item.revision === action.related))
      throw Error("Select an outstanding follow-up.");
    if (action.label === "Interview scheduled") stage = "Interview";
    event = { label: action.label, at: action.at, due: action.due, related: action.related };
  }
  return jobs.map((j, i) => i === action.index ? { ...j, stage, history: [...j.history, event] } : j);
}

export function openFollowUps(job: Job) {
  return job.history.flatMap((e, i) => e.label === "Follow-up due" && !job.history.some(h => h.related === i + 1)
    ? [{ revision: i + 1, due: e.due! }] : []);
}

const evidence = new Map([["java", "Sample coursework"], ["sql", "Sample database project"]]);
export function match(job: Job) {
  const coverage = (input: string) => skills(input).map(skill => ({ skill, evidence: evidence.get(skill) }));
  return { required: coverage(job.listing.required), preferred: coverage(job.listing.preferred),
    experience: job.listing.months === "" ? "No experience minimum specified" :
      `18 verified sample months / ${job.listing.months} required · ${18 >= Number(job.listing.months) ? "meets minimum" : "below minimum"}` };
}

export const draftKinds = ["Application", "Recruiter message", "Referral request"] as const;
export function draft(job: Job, kind: typeof draftKinds[number]) {
  const role = `the ${job.listing.title} role at ${job.listing.employer}`;
  const opening = { Application: `I would like to apply for ${role}.`, "Recruiter message": `Could you share more about the hiring process for ${role}?`,
    "Referral request": `Would you be comfortable considering a referral for ${role}?` }[kind];
  const matched = [...match(job).required, ...match(job).preferred].filter(s => s.evidence).map(s => s.skill);
  return opening + (matched.length ? ` My relevant skills include ${matched.join(", ")}.` : "");
}

export function localDay(at: number) {
  const date = new Date(at);
  return [date.getFullYear(), String(date.getMonth() + 1).padStart(2, "0"), String(date.getDate()).padStart(2, "0")].join("-");
}
export function dailySummary(jobs: Job[], day: string) {
  const counts = new Map<string, number>();
  for (const job of jobs) for (const event of job.history) {
    if (localDay(event.at) === day) counts.set(event.label, (counts.get(event.label) ?? 0) + 1);
  }
  return [...counts.entries()];
}
