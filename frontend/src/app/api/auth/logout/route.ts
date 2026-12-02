import { bff } from "@/server/bff-runtime";

export const dynamic = "force-dynamic";
export const POST = (request: Request) => bff.logout(request);
