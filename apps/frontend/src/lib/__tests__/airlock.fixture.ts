import type { Airlock, AirlockVersion, BuiltVersion, OpenedVersion, Space } from "../types";
import { emptyVersionForm } from "../version";

/** A space as the API answers it, with what a test overrides. */
export const spaceOf = (over: Partial<Space> = {}): Space => ({
  id: "acme",
  name: "Acme",
  description: "",
  developers: ["eric@example.com"],
  builders: [],
  roles: ["staff"],
  llms: [],
  data_sources: [],
  caller_role: "developer",
  created_by: "seed",
  created_by_name: null,
  created_at: "2026-09-01T00:00:00Z",
  updated_at: "2026-09-01T00:00:00Z",
  ...over,
});

/** An airlock without a version yet, as the API answers it, with what a test overrides. */
export const airlockOf = (over: Partial<Airlock> = {}): Airlock => ({
  id: "hr",
  space_id: "acme",
  name: "HR",
  description: "",
  roles: [],
  callers: ["*"],
  clients: [],
  tool_callers: [],
  conversations: { keep: false, retention_days: null },
  lending: null,
  llms: [],
  data_sources: [],
  tool_servers: [],
  revision: 1,
  versions: 0,
  created_by: "seed",
  created_by_name: null,
  created_at: "2026-09-01T00:00:00Z",
  updated_at: "2026-09-01T00:00:00Z",
  ...over,
});

/** A version before its first deploy, as the API answers it, with what a test overrides. */
export const versionOf = (over: Partial<AirlockVersion> = {}): AirlockVersion => ({
  airlock_id: "hr",
  version: "v1",
  description: "",
  revision: 1,
  endpoint: "http://aisolate.local/v1/spaces/acme/airlocks/hr/versions/v1/chat",
  created_by: "seed",
  created_by_name: null,
  created_at: "2026-09-01T00:00:00Z",
  updated_at: "2026-09-01T00:00:00Z",
  form: { ...emptyVersionForm(), version: "v1", llm: "granite" },
  main_llm: null,
  gateway_models: null,
  jar: null,
  borrowed: [],
  borrowed_errors: null,
  opened: false,
  built_from: null,
  built_by: null,
  state: null,
  invalid_reason: null,
  cluster_status: null,
  ...over,
});

/** A version opened for building, as a builder reads it, with what a test overrides. */
export const openedOf = (over: Partial<OpenedVersion> = {}): OpenedVersion => ({
  airlock_id: "acme-hr",
  airlock_name: "HR",
  version: "v1",
  description: "Answers on contracts",
  llm: "granite",
  prompt: "Answer from the contracts alone.",
  tools: [
    {
      name: "contracts",
      description: "Finds the contract of an employee.",
      data_source: "hr",
      lender: null,
      outside: false,
    },
    {
      name: "holidays",
      description: "Counts the days of leave left.",
      data_source: null,
      lender: null,
      outside: false,
    },
  ],
  models: [
    { id: "granite", model: "granite4.1:8b" },
    { id: "gpt", model: "granite4.1:8b" },
  ],
  max_prompt_chars: 8000,
  ...over,
});

/** A draft nora built from v1, as the API answers it, with what a test overrides. */
export const builtOf = (over: Partial<BuiltVersion> = {}): BuiltVersion => ({
  airlock_id: "acme-hr",
  version: "trial",
  description: "",
  state: "draft",
  built_from: "v1",
  built_by: "nora@example.com",
  testers: ["nora@example.com"],
  llm: "granite",
  prompt: "Answer from the contracts alone, briefly.",
  tools: ["contracts"],
  invalid_reason: null,
  publication_note: null,
  review_note: null,
  endpoint: "http://aisolate.local/v1/spaces/acme/airlocks/acme-hr/versions/trial/chat",
  revision: 1,
  created_at: "2026-12-01T00:00:00Z",
  updated_at: "2026-12-01T00:00:00Z",
  opened: openedOf(),
  ...over,
});
