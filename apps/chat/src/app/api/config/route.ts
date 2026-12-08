import { configResponse } from "@aisolate/ui/runtime-config";
import { connection } from "next/server";
import { readChatConfig } from "@/lib/config";

/** This install's addresses, from the pod's environment alone: the request is never read. */
export async function GET(): Promise<Response> {
  // Per request, never prerendered at build: the build has no install's values, and this holds
  // whether or not Cache Components is turned on, where `dynamic = "force-dynamic"` would not.
  await connection();
  return configResponse(readChatConfig(process.env));
}
