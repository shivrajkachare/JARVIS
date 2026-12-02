import { bff } from "@/server/bff-runtime";

export const dynamic = "force-dynamic";
export const GET = (request: Request) => bff.list(request);
export const POST = (request: Request) => bff.create(request);
