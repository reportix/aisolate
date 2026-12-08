/** The page's copy of its server's /api/config, loaded before anything that reads it renders. */
export type RuntimeConfig<T> = {
  load(): Promise<T>;
  get(): T;
  /** Tests fill or empty the store with it; the gate never needs to. */
  set(value: T | undefined): void;
};

export function createRuntimeConfig<T>(
  parse: (json: unknown) => T,
  fetcher?: typeof fetch,
): RuntimeConfig<T> {
  let value: T | undefined;
  let pending: Promise<T> | undefined;
  // Bumped by set(): a fetch started before it neither fills the store nor clears a newer load.
  let generation = 0;

  const fetchAndParse = async () => {
    // Looked up at each load, not at creation: a fetch stubbed or patched after import is used.
    const res = await (fetcher ?? fetch)("/api/config", { cache: "no-store" });
    if (!res.ok) throw new Error(`/api/config answered HTTP ${res.status}`);
    return parse(await res.json());
  };

  return {
    load() {
      if (value !== undefined) return Promise.resolve(value);
      // One fetch however many ask; a failed one is forgotten, so the next load retries.
      if (pending === undefined) {
        const started = generation;
        pending = fetchAndParse().then(
          (loaded) => {
            if (started === generation) value = loaded;
            return loaded;
          },
          (e: unknown) => {
            if (started === generation) pending = undefined;
            throw e;
          },
        );
      }
      return pending;
    },
    get() {
      if (value === undefined) {
        throw new Error("The configuration was read before /api/config answered");
      }
      return value;
    },
    set(next) {
      generation += 1;
      value = next;
      pending = undefined;
    },
  };
}
