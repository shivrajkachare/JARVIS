import { bff } from "@/server/bff-runtime";

export const dynamic = "force-dynamic";
type Context = { params: Promise<{ id: string }> };
export const GET = async (request: Request, context: Context) => bff.history(request, (await context.params).id);
export const POST = async (request: Request, context: Context) => bff.append(request, (await context.params).id);
