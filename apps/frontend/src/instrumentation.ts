/** Runs once before the server serves: a pod whose addresses cannot be read does not start. */
export async function register(): Promise<void> {
  // process.exit is Node's; the edge runtime serves nothing of the AIsolate UI.
  if (process.env.NEXT_RUNTIME !== "nodejs") return;
  const { failStartOn } = await import("@aisolate/ui/runtime-config");
  const { readUiConfig } = await import("./lib/config");
  failStartOn(() => readUiConfig(process.env));
}
