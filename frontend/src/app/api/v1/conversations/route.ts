import { NextResponse } from "next/server";

export const dynamic = "force-dynamic";

function unavailable() {
  const requestId = crypto.randomUUID();
  return NextResponse.json({
    type: "urn:jarvis:problem:backend-not-configured",
    title: "Backend unavailable",
    status: 503,
    code: "BACKEND_AUTH_NOT_CONFIGURED",
    detail: "Authenticated conversation access is not configured.",
    requestId,
  }, {
    status: 503,
    headers: {
      "Content-Type": "application/problem+json",
      "Cache-Control": "no-store",
      "X-Request-Id": requestId,
      "X-Correlation-Id": crypto.randomUUID(),
    },
  });
}

export const GET = unavailable;
export const POST = unavailable;
