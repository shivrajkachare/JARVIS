/** @typedef {import("../types/assistant").Conversation} Conversation */
/** @typedef {import("../types/assistant").ProblemDetails} ProblemDetails */

export const API_MODE = Object.freeze({ FIXTURE: "fixture", BACKEND: "backend" });

/** @param {string | undefined} configuredMode @param {string | undefined} nodeEnv */
export function resolveMode(configuredMode, nodeEnv) {
  if (configuredMode === API_MODE.FIXTURE && nodeEnv !== "production") return API_MODE.FIXTURE;
  if (configuredMode === API_MODE.BACKEND) return API_MODE.BACKEND;
  return "disabled";
}

export function createId() {
  return globalThis.crypto.randomUUID();
}

export function fixtureReply(text) {
  const clean = text.trim();
  if (!clean) throw new TypeError("Message text is required.");
  return `Fixture response: I received “${clean.slice(0, 240)}”. The authenticated AI service is not connected in this preview.`;
}

/** @param {string} mode @param {typeof fetch} [fetchImpl] */
export async function listConversations(mode, fetchImpl = fetch) {
  if (mode === API_MODE.FIXTURE) return { items: [], nextCursor: null };
  if (mode !== API_MODE.BACKEND) throw new Error("Frontend mode is not configured.");
  const response = await fetchImpl("/api/v1/conversations", { cache: "no-store" });
  if (!response.ok) throw await safeProblem(response);
  return response.json();
}

/** @param {Response} response */
async function safeProblem(response) {
  try {
    const body = await response.json();
    return new Error(typeof body.detail === "string" ? body.detail : `Backend unavailable (${response.status}).`);
  } catch {
    return new Error(`Backend unavailable (${response.status}).`);
  }
}
