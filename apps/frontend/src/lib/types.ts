/**
 * A Postgres database an airlock's code reads, by id. Its user and password sit in a Secret
 * AIsolate keeps; they are never returned, only the Secret's name.
 */
export type DataSource = {
  /** The name the code asks for: lowercase letters, digits, _ or -. */
  id: string;
  /** Its JDBC URL, without credentials. */
  url: string;
  /** Read-only: the Secret holding the user and password; "" while none is stored. */
  secret_ref: string;
};

/** A data source row as a save carries it: the user and password, write-only, when typed. */
export type DataSourceInput = DataSource & { username?: string; password?: string };

/**
 * A model server and the model it serves, by id: the same entry chats or embeds, as far as its
 * model can. AIsolate, a space and an airlock each define their own; the same id nearer the
 * airlock replaces the farther one.
 */
export type Llm = {
  /** What aisolate.yaml's `llm` and the code's `aisolate.llm(id)` name: lowercase letters, digits, _ or -. */
  id: string;
  /** The model client the airlock runs: ollama, openai for an OpenAI-compatible server, or bedrock for Amazon Bedrock. */
  provider: string;
  /** The model server's base URL; an OpenAI-compatible one's with its version path. */
  url: string;
  /** The model's name as the server lists it, e.g. granite4.1:8b. */
  model: string;
  /** Read-only: the Secret holding an OpenAI-compatible model's API key or a Bedrock model's two access keys; "" or null while none is. */
  secret_ref?: string | null;
};

/**
 * A model row as a save carries it: the API key, or a Bedrock model's access key ID and secret
 * access key, write-only, when typed.
 */
export type LlmInput = Llm & {
  api_key?: string;
  access_key_id?: string;
  secret_access_key?: string;
};

/** An LLM or a data source AIsolate defines for every space: `updated_at` is what an edit was read at. */
export type Global<R> = R & { updated_at: string };

/** Who defines an LLM or a data source one level sees, nearest first; a version defines LLMs only. */
export type Origin = "version" | "airlock" | "space" | "global";

/** A space: the roles every airlock of it admits, its developers, and the LLMs and data sources they share. */
export type Space = {
  id: string;
  name: string;
  description: string;
  /** The e-mails of who edits it in the AIsolate UI; they do not ask by being listed. */
  developers: string[];
  /** The roles of a token that may ask every airlock of the space. */
  roles: string[];
  /** Its own; AIsolate's come with every space. */
  llms: Llm[];
  data_sources: DataSource[];
  /** What the signed-in person may do here: the admin all, a developer its airlocks. */
  caller_role: "admin" | "developer" | null;
  /** The username of who created it; `created_by_name` is the name shown. */
  created_by: string | null;
  created_by_name: string | null;
  created_at: string;
  updated_at: string;
};

export type SpaceForm = Omit<
  Space,
  | "llms"
  | "data_sources"
  | "caller_role"
  | "created_by"
  | "created_by_name"
  | "created_at"
  | "updated_at"
> & {
  llms: LlmInput[];
  data_sources: DataSourceInput[];
};

/**
 * Whether an airlock keeps each person's conversations, and for how many idle days; null leaves
 * the days to the install's default. Off is exactly `{ keep: false, retention_days: null }`.
 */
export type Conversations = { keep: boolean; retention_days: number | null };

/**
 * An airlock: its name, which roles may ask it, the LLMs and data sources it defines over the
 * space's for its versions, and how many versions it has. It runs nothing itself: each version
 * does, on its own endpoint. A save from the UI sends the identity, roles and catalogs
 * ({@link AirlockForm}).
 */
export type Airlock = {
  id: string;
  space_id: string;
  name: string;
  description: string;
  /** The roles that may ask it besides the space's; maybe none. */
  roles: string[];
  /** The OAuth clients (azp) they may ask from; `*` admits any. */
  callers: string[];
  /** The machine clients (azp, exact) it admits on a token without an e-mail; maybe none. */
  clients: string[];
  /** Whether it keeps conversations; a save that leaves it out switches them off. */
  conversations: Conversations;
  llms: Llm[];
  data_sources: DataSource[];
  /** Counts its saves, the UI's and the deploys'. */
  revision: number;
  /** How many versions it has, not the versions themselves. */
  versions: number;
  /** The username of who created it; `created_by_name` is the name shown. */
  created_by: string | null;
  created_by_name: string | null;
  created_at: string;
  updated_at: string;
};

export type AirlockForm = Omit<
  Airlock,
  | "space_id"
  | "llms"
  | "data_sources"
  | "revision"
  | "versions"
  | "created_by"
  | "created_by_name"
  | "created_at"
  | "updated_at"
> & { llms: LlmInput[]; data_sources: DataSourceInput[] };

/** The pipeline stage a handler runs in. */
export type Stage = "context_prep" | "memory" | "verifier";

/** What `aisolate deploy` brought to a version, read-only: its tools and handlers. */
export type Code = {
  digest: string;
  size: number;
  /** The code's language, python or java. */
  language: string;
  /** Each tool with the plugin that publishes it and the data source that plugin reads. */
  tools: { name: string; description: string; plugin: string; data_source: string }[];
  /**
   * A handler's `description` is its annotation's plain words, null when it gives none; its
   * `data_sources` the ids it says it reads, empty when it names none.
   */
  handlers: {
    name: string;
    stage: Stage;
    order: number;
    description: string | null;
    data_sources: string[];
  }[];
};

/**
 * What one version runs, in the order an exchange runs it, as `aisolate deploy` set it from the
 * project's aisolate.yaml: a save of the description sends it back untouched. The handlers and
 * tools it lists are its code's.
 */
export type VersionForm = {
  /** Its name, fixed once created: lowercase letters, digits and dashes. */
  version: string;
  description: string;
  /** The context preparators it runs, by class name. */
  context_preparators: string[];
  /** The conversation memories it runs, by class name. */
  memory_handlers: string[];
  /** The id of the LLM that answers, from its own, its airlock's, its space's or AIsolate's. */
  llm: string;
  /** What the model is told; blank, the server's default prompt. */
  prompt: string;
  /** The tools of its code the model may call. */
  tools: string[];
  /** The answer verifiers it runs, by class name. */
  verifiers: string[];
  /** Its own, never with an API key; the airlock's, the space's and AIsolate's come with it. */
  llms: Llm[];
};

/** What a version save carries: the form, its models as rows ({@link LlmInput}). */
export type VersionInput = Omit<VersionForm, "llms"> & { llms: LlmInput[] };

/**
 * One version of an airlock, what runs, on its own endpoint: its form, the LLM that answers and
 * the code `aisolate deploy` brought. `updated_at` is what an edit was read at.
 */
export type AirlockVersion = {
  airlock_id: string;
  version: string;
  description: string;
  /** Counts its saves, the UI's and the deploys'. */
  revision: number;
  /** Where it answers: a whole URL, or a path on the API's host (see endpointUrl). */
  endpoint: string;
  /** The username of who created it; `created_by_name` is the name shown. */
  created_by: string | null;
  created_by_name: string | null;
  created_at: string;
  updated_at: string;
  form: VersionForm;
  /** The LLM its `llm` names, and where that is defined; null while it names none it sees. */
  main_llm: (Llm & { from: Origin }) | null;
  /** Its code (the wire's name for it); null until `aisolate deploy` brings it. */
  jar: Code | null;
};
