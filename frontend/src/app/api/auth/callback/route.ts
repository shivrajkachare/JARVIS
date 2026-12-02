import { bff } from "@/server/bff-runtime";

export const dynamic = "force-dynamic";
export const GET = (request: Request) => bff.callback(request);
