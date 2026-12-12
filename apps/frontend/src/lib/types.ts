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
 * An outside tool server an airlock's connectors offer the tools of, by id: the organisation's own
 * server of the Model Context Protocol. Only an airlock defines one. Its client's secret sits in a
 * Secret AIsolate keeps, under the key `clientSecret`; it is never returned, only the Secret's name.
 */
export type ToolServer = {
  /** The name a connector gives it: lowercase letters, digits, _ or -. */
  id: string;
  /** Its address: https, or http for a service inside the cluster. */
  url: string;
  /** The audience the server's tokens name. */
  audience: string;
  /** The identity provider's client that exchanges the person's token; null for AIsolate's own. */
  client_id: string | null;
  /** Read-only: the Secret holding the client's secret; "" while none is stored. */
  secret_ref: string;
};

/** A tool server row as a save carries it: the client's secret, write-only, when typed. */
export type ToolServerInput = ToolServer & { client_secret?: string };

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

/**
 * A space: the roles every airlock of it admits, its developers and builders, and the LLMs and
 * data sources they share.
 */
export type Space = {
  id: string;
  name: string;
  description: string;
  /** The e-mails of who edits it in the AIsolate UI; they do not ask by being listed. */
  developers: string[];
  /**
   * The e-mails of who builds versions in it from those a developer opened, and reaches nothing
   * else of it. A save sends the list back as read: `[]` takes every builder off the space.
   */
  builders: string[];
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
 * What an airlock lends to other teams' airlocks: the version whose tools are lent, and for each
 * borrowing airlock, with its space, the tools lent to it, by the names that version lists.
 */
export type Lending = {
  /** A chat version of the airlock that is no draft, or a connector; a gateway runs no tool. */
  version: string;
  /** One entry per borrowing airlock; none lends nothing. */
  to: { space: string; airlock: string; tools: string[] }[];
};

/**
 * An airlock: its name, which roles may ask it, the LLMs and data sources it defines over the
 * space's for its versions, its own tool servers, and how many versions it has. It runs nothing
 * itself: each version does, on its own endpoint. A save from the UI sends the identity, roles,
 * catalogs and tool servers ({@link AirlockForm}).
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
  /**
   * The OAuth clients (azp, exact) that may call its governed tools directly, through each
   * version's door; none: the tools stay closed. Rows leave AIsolate through them.
   */
  tool_callers: string[];
  /** Whether it keeps conversations; a save that leaves it out switches them off. */
  conversations: Conversations;
  /**
   * The tools it lends; null when it has no lending. A save that leaves it out, or sends null,
   * withdraws every entry, so every save from the UI sends it back ({@link AirlockForm}).
   */
  lending: Lending | null;
  llms: Llm[];
  data_sources: DataSource[];
  /**
   * The outside tool servers its connectors take their tools from; maybe none. A save that leaves
   * them out, or sends null, takes every one off, so every save from the UI sends them back
   * ({@link AirlockForm}).
   */
  tool_servers: ToolServer[];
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
  | "tool_servers"
  | "revision"
  | "versions"
  | "created_by"
  | "created_by_name"
  | "created_at"
  | "updated_at"
> & { llms: LlmInput[]; data_sources: DataSourceInput[]; tool_servers: ToolServerInput[] };

/** The pipeline stage a handler runs in. */
export type Stage = "context_prep" | "memory" | "verifier";

/** What `aisolate deploy` brought to a version, read-only: its tools and handlers. */
export type Code = {
  digest: string;
  size: number;
  /** The code's language, python or java. */
  language: string;
  /**
   * Each tool with the plugin that publishes it and the data source that plugin reads, and the
   * input it takes as a JSON schema: null when the code does not say, as code deployed before it did.
   */
  tools: {
    name: string;
    description: string;
    plugin: string;
    data_source: string;
    input_schema?: Record<string, unknown> | null;
  }[];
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
  /**
   * The tools of its code the model may call; a connector's, the tools of its server it offers, by
   * the server's names.
   */
  tools: string[];
  /** The answer verifiers it runs, by class name. */
  verifiers: string[];
  /** Its own, never with an API key; the airlock's, the space's and AIsolate's come with it. */
  llms: Llm[];
  /**
   * A gateway's: the models a caller may name, by id from what the airlock sees, and the machine
   * clients that may name the person (AIsolate-On-Behalf-Of). null on a chat version.
   */
  gateway: { models: string[]; on_behalf_of: string[] } | null;
  /**
   * A connector's: the airlock's tool server whose tools it offers, by id. null on any other
   * version. A form with both blocks is a connector alone, as the backend reads it.
   */
  connector: { tool_server: string } | null;
};

/**
 * One of a gateway's models as it resolves, and where it is defined; everything but its id is null
 * while no level defines it.
 */
export type GatewayModel = {
  id: string;
  provider: string | null;
  url: string | null;
  model: string | null;
  from: Origin | null;
};

/** What a version save carries: the form, its models as rows ({@link LlmInput}). */
export type VersionInput = Omit<VersionForm, "llms"> & { llms: LlmInput[] };

/**
 * One version of an airlock, what runs, on its own endpoint: its form, the LLM that answers and
 * the code `aisolate deploy` brought. A gateway's endpoint is its OpenAI base URL; it names no LLM
 * that answers, and offers its models. A connector has neither endpoint nor model: it offers a tool
 * server's tools for other airlocks to borrow. `updated_at` is what an edit was read at.
 */
export type AirlockVersion = {
  airlock_id: string;
  version: string;
  description: string;
  /** Counts its saves, the UI's and the deploys'. */
  revision: number;
  /**
   * Where it answers: a whole URL, or a path on the API's host (see endpointUrl). null on a
   * connector, which is never asked.
   */
  endpoint: string | null;
  /** The username of who created it; `created_by_name` is the name shown. */
  created_by: string | null;
  created_by_name: string | null;
  created_at: string;
  updated_at: string;
  form: VersionForm;
  /**
   * The LLM its `llm` names, and where that is defined; null while it names none it sees, and on a
   * gateway and a connector.
   */
  main_llm: (Llm & { from: Origin }) | null;
  /** A gateway's models in its order, each as it resolves; null on any other version. */
  gateway_models: GatewayModel[] | null;
  /** Its code (the wire's name for it); null until `aisolate deploy` brings it. */
  jar: Code | null;
  /**
   * One entry for each borrowed name its tools list, in order; none when it borrows nothing.
   * `lent` is whether the tool is lent to its airlock now, and false whatever the reason: the
   * page says no more than that.
   */
  borrowed: Borrowed[];
  /**
   * The failed borrowed calls and unavailable tools of the last 24 hours, none from before the
   * version was created, by lending airlock; `[]` when there are none, null on a list's version
   * and when the backend could not read them.
   */
  borrowed_errors: BorrowedErrors[] | null;
  /** Whether a developer opened it for building: its space's builders build versions from it. */
  opened: boolean;
  /**
   * A built version's: the opened version it follows, its builder's e-mail, where it stands, and
   * why it no longer fits that version and so runs nothing. Each is null on a developer's version,
   * and the reason while it fits.
   */
  built_from: string | null;
  built_by: string | null;
  state: BuiltState | null;
  invalid_reason: string | null;
  /**
   * A connector's state as the controller last reported it on its AirlockVersion for its current
   * spec: `Pending`, `Ready` or `Invalid`, and its sentences. Only the single version's answer
   * carries it, and only a connector's: null on any other version, in a list, on a save's answer,
   * without a cluster, when the read failed, and until the controller has reported.
   */
  cluster_status: { phase: string; problems: string[] } | null;
};

/** A space the signed-in person builds in, as the building pages show it, and their role there. */
export type BuildSpace = {
  id: string;
  name: string;
  description: string;
  /** One the space lists as both developer and builder is its developer. */
  caller_role: "admin" | "developer" | "builder";
};

/**
 * A version a developer opened for building: what a version built from it starts as and may choose
 * among. A model shows by its id and name alone, a data source by its id.
 */
export type OpenedVersion = {
  airlock_id: string;
  airlock_name: string;
  version: string;
  description: string;
  /** The model it answers with, by id; "" when it defines that model itself, so none is picked. */
  llm: string;
  prompt: string;
  /** The tools it lists, in its order; not every tool its code publishes. */
  tools: {
    name: string;
    /** Empty for a borrowed name. */
    description: string;
    data_source: string | null;
    /** The airlock that lends a borrowed tool; null for the version's own. Never whether it is lent. */
    lender: string | null;
    /** True when that lender lends it now from a connector; false otherwise, and never a claim that it is not lent. */
    outside: boolean;
  }[];
  /** What a version built from it may pick: its airlock's, space's and AIsolate's; not its own. */
  models: { id: string; model: string }[];
  /** The longest prompt a builder may write, in characters. */
  max_prompt_chars: number;
};

/**
 * A built version as its builder fills it in: the version it is built from, and the model, prompt
 * and tools it answers with. Its handlers, roles and data sources are the opened version's.
 */
export type BuildForm = {
  airlock_id: string;
  /** An opened version, or a published version its builder built, which follows the same one. */
  from: string;
  /** Its name, fixed once created. */
  version: string;
  description: string;
  llm: string;
  prompt: string;
  tools: string[];
  /** Who may ask it while it is a draft, by e-mail; its builder always may. */
  testers: string[];
};

/** Where a built version stands; whether it is Invalid is `invalid_reason`, beside it. */
export type BuiltState = "draft" | "awaiting_approval" | "published" | "stopped" | "withdrawn";

/** A version built in the AIsolate UI: what its builder chose, where it stands, what it follows. */
export type BuiltVersion = {
  airlock_id: string;
  version: string;
  description: string;
  state: BuiltState;
  /** The opened version it follows, whose current code it runs. */
  built_from: string;
  /** Its builder's e-mail. */
  built_by: string;
  /** Who may ask it while it is a draft, its builder first; null once published. */
  testers: string[] | null;
  /** Not always among `opened.models`: a model it may no longer pick is why it is Invalid. */
  llm: string;
  prompt: string;
  tools: string[];
  /** Why it no longer fits the version it follows, and so runs nothing; null while it fits. */
  invalid_reason: string | null;
  /** What its builder wrote when asking to publish it; null for none. */
  publication_note: string | null;
  /** What the reviewer wrote when refusing that; null for none. */
  review_note: string | null;
  /** Where it answers, as a version's endpoint. */
  endpoint: string;
  /** Counts its saves. */
  revision: number;
  created_at: string;
  /** What a save or an approval was read at. */
  updated_at: string;
  /** The version it follows as it is now, with what a save may choose among. */
  opened: OpenedVersion;
};

/**
 * What an airlock holds of its people's conversations: numbers alone, never a question or an
 * answer. `retention_days` is the idle days in force; `oldest` is null with no conversation.
 */
export type ConversationStats = {
  retention_days: number;
  conversations: number;
  people: number;
  exchanges: number;
  oldest: string | null;
};

/** What a built version's exchanges came to: numbers alone, never what was asked or answered. */
export type Counts = {
  exchanges: number;
  /** Those that ended in "I don't know". */
  dont_know: number;
  /** The verdicts its verifiers gave, every verifier of every exchange. */
  verifications: { pass: number; warn: number; fail: number };
};

/**
 * One row of the record of a space's versions: a step, who took it and when. The space, airlock
 * and version are named as they were then; the record outlives them.
 */
export type VersionEvent = {
  /** The next page is the rows before the oldest one's id. */
  id: number;
  at: string;
  /** Who took the step; `aisolate` for the backend's own. */
  actor: string;
  action:
    | "opened"
    | "closed"
    | "built"
    | "publication_asked"
    | "approved"
    | "refused"
    | "withdrawn"
    | "stopped"
    | "restarted"
    | "invalid"
    | "repaired";
  space: string;
  airlock: string;
  version: string;
  /** The version's builder; null on a developer's version. */
  built_by: string | null;
  /** The version built from, a request's or refusal's note, why Invalid, how long idle; or null. */
  note: string | null;
};

/**
 * A tool the version borrows, by its full name `<airlock>/<tool>`, and whether it is lent now.
 * `outside` is true when the airlock it names lends it to this one now
 * from a connector, the offer of an outside tool server.
 */
export type Borrowed = { name: string; airlock: string; lent: boolean; outside: boolean };

/** A lending airlock, by its space and id. */
export type AirlockRef = { space: string; airlock: string };

/** The failed borrowed calls and unavailable tools of one lending airlock: each error word with its count. */
export type BorrowedErrors = { airlock: string; errors: Record<string, number> };

/**
 * The airlock that lends a borrowed tool: its id, with the space it lends from when the line names
 * it, and the version that served the call when it is a string.
 */
export type Lender = {
  space?: string;
  airlock: string;
  version?: string;
  /** What the lending version is: a chat version's airlock, or a connector (an outside tool server). */
  kind?: "airlock" | "connector";
};

/**
 * A borrowing airlock, with its space: an id can be freed and taken by another team. A line of the
 * audit log adds the version, as the borrowing pod stated it: nothing proves it.
 */
export type Borrower = { space: string; airlock: string; version?: string };

/** A model as the lending record names it: the id a version names, and what it resolved to. */
export type LendingModel = { id: string; provider: string; model: string };

/**
 * A version the lending could be moved to, and what moving it there would take from whom: the lent
 * tools it does not list (every one when it runs nothing), and those it lists with another input
 * schema than the lending version's, where both codes say.
 */
export type Move = {
  version: string;
  lacks: { tool: string; borrowers: Borrower[] }[];
  changed: { tool: string; borrowers: Borrower[] }[];
};

/**
 * What the lending team reads of its airlock's lending: names of airlocks, versions and models,
 * and numbers; no text a person wrote and no person's e-mail.
 */
export type LendingOverview = {
  lending: Lending | null;
  /**
   * One per entry, in the block's order. `lends` is false while its lending version cannot lend or
   * the airlock is not in that space; `versions` are the borrowing airlock's versions that run and
   * list a tool the entry lends, each with the model that answers it and the connectors it borrows from.
   */
  borrowers: (Borrower & {
    tools: string[];
    lends: boolean;
    versions: { version: string; models: LendingModel[]; connectors: AirlockRef[] }[];
  })[];
  /** The calls lent to each borrowing airlock by UTC day (`YYYY-MM-DD`), the last 30 days. */
  calls: (Borrower & { day: string; calls: number; people: number })[];
  /** One per other chat version of the airlock that is no draft. */
  moves: Move[];
};

/**
 * One row of the lending record: a change of what an airlock lends, or of the models a borrowing
 * version answers with, who caused it and when. Named as they were then; the record outlives them.
 */
export type LendingEvent = {
  /** The next page is the rows before the oldest one's id. */
  id: number;
  at: string;
  /**
   * Whose save caused it; `aisolate` for the backend's own. Null on a `borrower_version` row for a
   * developer of the lending space: a person of the borrowing space is not shown.
   */
  actor: string | null;
  event: "lent" | "tools_changed" | "version_moved" | "withdrawn" | "borrower_version";
  space: string;
  airlock: string;
  /** The lending version; on `version_moved` the new one. */
  version: string;
  /** Null on `version_moved`. */
  borrower: Borrower | null;
  /** What is lent on `lent` and after a `tools_changed`, what was lent on `withdrawn`; else null. */
  tools: string[] | null;
  tools_before: string[] | null;
  version_before: string | null;
  /** The borrowing airlock's version a `borrower_version` is about. */
  borrowing_version: string | null;
  /** The model that answers that version, empty when none resolves; null on the other events. */
  models: LendingModel[] | null;
  /** The connectors that lend that version a tool now, by space then airlock; `[]` when none, null on the other events. */
  connectors: AirlockRef[] | null;
  /** On `withdrawn` only. */
  why: "removed" | "version" | "deleted" | null;
  /**
   * Whether the row is new to a developer whose token carries an e-mail; null for the admin,
   * the auditor (even one who develops the space) and a developer without an e-mail.
   */
  unseen: boolean | null;
};
