# The Web Images Take Their Addresses at Start Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** The AIsolate UI and the chat read every address from the pod's environment when the server starts, so the
release pipeline publishes `aisolate/ui` and `aisolate/chat` and the chart pins and configures them from its hosts.

**Architecture:** Each image's Node server checks its `AISOLATE_UI_*` / `AISOLATE_CHAT_*` variables in
`instrumentation.ts` (exit 1 on a bad one) and answers them at `GET /api/config`, no-store. A client gate at the root
layout fetches that route once and fills a store before anything renders; `env.ts` keeps its getters and reads the
store. The chart renders the variables from its hosts and pins the two images like the other seven.

**Tech Stack:** Next 16.4.6 (App Router, standalone output), React 19.3, TypeScript 6, vitest 5 (node environment,
`renderToStaticMarkup`), oidc-client-ts 3.5; Helm 3 with `yq`, `jq` and readme-generator-for-helm; GitLab CI with the
fleet's `release@1` component.

**Spec:** `docs/superpowers/specs/2026-12-08-web-runtime-config-design.md`. Its Decisions are this plan's.

## Global Constraints

- **Two repositories, one branch name each:** `feat/web-runtime-config` in `/home/federico/reportix/aisolate/aisolate`
  (the product, the spec and this plan) and in `/home/federico/reportix/aisolate/charts/aisolate` (the chart). Work in
  these checkouts: no clone, no copy, no git worktree.
- **The chart's merge request merges first, then the product's** (spec §8). Merging is Federico Cavalieri's call: never
  merge unasked. Auto-merge, when he asks for it, through the API with the head's sha:
  `glab api -X PUT "projects/<id>/merge_requests/<iid>/merge?auto_merge=true&sha=<head>"`, never
  `glab mr merge --auto-merge`. No tag, no chart release: those are his.
- **No customer names and no person outside the demo cast** in code, comments, documents, test data, commits, branch
  names or merge requests. Never print a password or a token.
- **The repositories' conventions** (`CONTRIBUTING.md` of each):
  - Conventional Commits, each signed off (`git commit -s`) and ending with
    `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
  - AIsolate's words: airlock, version, space, builder, developer, tester, exchange, the AIsolate UI. Never
    "application", "app" or "turn" in prose.
  - A change to behaviour updates its page in `docs/` (product) or the README (chart) in the same merge request. The
    product's merge request bumps `version=` in `gradle.properties`; the chart's bumps `version` in `chart/Chart.yaml`.
  - Web tests are named `given<State>_when<Action>_then<Outcome>`, with `// Arrange`, `// Act`, `// Assert`; the same
    logic over several inputs is one `it.each`. Comments say why, not what.
  - A new chart behaviour gets an invariant in `tests/chart/verify-render-invariants.sh`; every value a template reads
    has a `## @param` line.
- **No new dependency**, in either workspace.
- **The variable names, defaults and rules are the spec's §3 and §5, verbatim.** No source under `apps/frontend/src`,
  `apps/chat/src` or `libs/ui/src` reads a `NEXT_PUBLIC_` variable once Tasks 2 and 3 are done.
- **The product's gate:** `npm run lint && npm run format && npm test && npm run build` from the repository root. The
  chart's: `README_GENERATOR_BIN=<generator> tests/chart/test.sh`. A generator: `npm ci` in
  `/home/federico/reportix/reportix/readme-generator-for-helm` (its `node_modules` is ignored), then a two-line wrapper
  script in the session's scratchpad that runs `node <that checkout>/bin/index.js "$@"`.
- **Side by side:** Tasks 2 and 3 touch separate workspaces and may run at once; Task 6 is in the other repository and
  may run beside any product task. Side-by-side implementers commit with `git commit -s <paths…>` in one command and
  never edit one file at once.

## Review Focus

- **A value with spaces or a trailing newline** (a YAML block scalar, a hand-edited Deployment): trimmed before it is
  checked, so `" https://api.example.com/\n"` is `https://api.example.com`. Test in Task 1.
- **An optional variable set to an empty string** (a chart that renders `""`): the same as unset, so the default
  applies (docs, source, client id) or the feature is off (trace, chat). Test in Task 2.
- **The trace template keeps `{trace_id}` literally,** in a path or in a query: URL parsing encodes `{` as `%7B`, so the
  value served is the trimmed text, checked through a copy with a sample id put in. Test in Task 1.
- **A base URL with a path or a port** (a backend behind `/aisolate`, on `:8443`): kept, the trailing `/` alone
  trimmed, so `${backendUrl}/v1` never has `//`. Test in Task 1.
- **`/api/config` failing** (the pod restarting under the browser): a banner with Try again, never a blank page and
  never a sign-in redirect. Test in Task 1.

---

### Task 1: The shared pieces in `libs/ui`

**Files:**
- Create: `libs/ui/src/runtime-config.ts` (server-safe: no React), `libs/ui/src/lib/runtimeConfig.ts`,
  `libs/ui/src/components/RuntimeConfigGate.tsx`
- Modify: `libs/ui/package.json` (`exports`), `libs/ui/src/index.ts`
- Test: `libs/ui/src/__tests__/runtime-config.test.ts`, `libs/ui/src/lib/__tests__/runtimeConfig.test.ts`,
  `libs/ui/src/components/__tests__/RuntimeConfigGate.test.ts` (the workspace's vitest include already covers them)

**Interfaces:**
- Produces, at `@aisolate/ui/runtime-config` (`"./runtime-config": "./src/runtime-config.ts"` in `exports`):
  - `class ConfigError extends Error { readonly variable: string }`, message `` `${variable} ${rule}` ``.
  - `type Env = Record<string, string | undefined>`.
  - `configReader(env: Env, allowHttpVariable: string): ConfigReader` with
    - `url(variable: string, opts?: { base?: boolean; placeholder?: string }): string | null`
    - `text(variable: string): string | null`
    - `flag(variable: string): boolean`
  - `notSet(variable: string, buildArgument: string): never`
  - `configResponse(values: unknown): Response`
  - `failStartOn(read: () => unknown): void`
- Produces, at `@aisolate/ui`:
  - `type RuntimeConfig<T> = { load(): Promise<T>; get(): T; set(value: T | undefined): void }`
  - `createRuntimeConfig<T>(parse: (json: unknown) => T, fetcher?: typeof fetch): RuntimeConfig<T>`
  - `RuntimeConfigGate<T>(props: { config: RuntimeConfig<T>; children: ReactNode }): ReactNode`
  - `GateView(props: { status: "loading" | "failed" | "ready"; children: ReactNode }): ReactNode`

The rules, each a `ConfigError` with exactly this `rule` text (`<allow>` is `allowHttpVariable`):

| Input | `rule` |
|---|---|
| does not parse, or no host | `must be a URL with a host` |
| scheme other than `https:`, or `http:` without `<allow>` true | `` `must be an https: URL (http: needs ${allow}=true)` `` |
| a user or a password | `must not carry a user or a password` |
| `base` and a query or a fragment | `must not carry a query or a fragment` |
| `placeholder` absent from the text | `` `must contain ${placeholder}` `` |
| `flag` neither `true` nor `false` (any case) | `must be true or false` |
| `notSet` | `` `is not set (it replaces the build argument ${buildArgument})` `` |

`url` trims the text first and returns `null` for an absent or blank variable. With `base` it returns the parsed
`href` without its trailing `/`; with `placeholder` it checks a copy with the placeholder replaced by
`0af7651916cd43dd8448eb211c80319c` and returns the trimmed text; otherwise the parsed `href`. `text` returns the trimmed
text or `null`. No message contains the value.

- [ ] **Step 1: Write the failing tests for `configReader`**

`runtime-config.test.ts`, with `const ALLOW = "X_ALLOW_HTTP"`:
- `givenAMalformedUrl_whenRead_thenRefusedNamingTheVariableNotTheValue` (`it.each`): for `"not a url"`, `"https://"`,
  `"ftp://x.example.com"`, `"javascript:alert(1)"`, `"http://x.example.com"` (no allow),
  `"https://user:hunter2@x.example.com"`, and `"https://x.example.com/?q=1"` / `"https://x.example.com/#f"` with
  `{ base: true }`: `toThrow(ConfigError)`, `error.variable === "X_URL"`, message starts with `"X_URL "`, and the
  message contains none of `hunter2`, `x.example.com`, `alert`.
- `givenHttpAllowed_whenRead_thenHttpAccepted`: `{ X_URL: "http://localhost:8080", X_ALLOW_HTTP: "TRUE" }` →
  `"http://localhost:8080"`.
- `givenSpacesAndATrailingSlash_whenReadAsBase_thenTrimmed`: `" https://API.example.com/ \n"` → `"https://api.example.com"`.
- `givenAPathAndAPort_whenReadAsBase_thenKept`: `"https://example.com:8443/aisolate/"` → `"https://example.com:8443/aisolate"`.
- `givenATraceTemplate_whenRead_thenThePlaceholderIsKeptLiterally` (`it.each`):
  `"https://jaeger.example.com/trace/{trace_id}"` and `"https://jaeger.example.com/search?traceID={trace_id}"` come back
  unchanged; `"https://jaeger.example.com/trace/"` throws with rule `must contain {trace_id}`.
- `givenABlankVariable_whenRead_thenNull`: `url` and `text` of `""`, `"  "` and an absent key → `null`.
- `givenAFlag_whenRead_thenOnlyTrueOrFalse`: `"true"`, `"False"`, absent → `true`, `false`, `false`; `"yes"` throws.
- `givenNotSet_whenThrown_thenTheBuildArgumentIsNamed`: message
  `"X_URL is not set (it replaces the build argument NEXT_PUBLIC_X)"`.
- `givenValues_whenAnswered_thenJsonAndNoStore`: `configResponse({ a: 1 })` has `Cache-Control: no-store` and body `{"a":1}`.
- `givenAConfigError_whenTheServerStarts_thenItLogsTheMessageAndExits1`: with `process.exit` and `console.error` spied,
  `failStartOn(() => { throw new ConfigError("X_URL", "must be a URL with a host"); })` calls
  `console.error("AIsolate: X_URL must be a URL with a host")` and `process.exit(1)`; another error logs
  `"AIsolate: the configuration could not be read"` and exits 1; no error does neither.

- [ ] **Step 2: Run them to see them fail**

Run: `npm test -w libs/ui` — Expected: FAIL, `runtime-config` does not exist.

- [ ] **Step 3: Implement `libs/ui/src/runtime-config.ts` and its `exports` entry**

- [ ] **Step 4: Run them to see them pass**

Run: `npm test -w libs/ui` — Expected: PASS.

- [ ] **Step 5: Write the failing tests for the store and the gate**

`runtimeConfig.test.ts`, with a fake `fetcher`:
- `givenNothingLoaded_whenRead_thenThrows`: `get()` throws `"The configuration was read before /api/config answered"`.
- `givenTheRoute_whenLoaded_thenParsedOnceWithNoStore`: two `load()` calls make one fetch of `"/api/config"` with
  `{ cache: "no-store" }`; `get()` returns `parse`'s result.
- `givenAFailedFetch_whenLoadedAgain_thenItRetries`: a 503 then a 200: the first `load()` rejects, the second resolves,
  two fetches.

`RuntimeConfigGate.test.ts` (`renderToStaticMarkup`):
- `givenNoConfig_whenRendered_thenLoadingAndNoChildren`: contains `Loading…`, not the child's text.
- `givenAConfig_whenRendered_thenTheChildren`: after `set(value)`, the child's text.
- `givenAFailedLoad_whenShown_thenABannerToTryAgain`: `GateView` with `status: "failed"` contains
  `Can't load this install's settings` and `Try again`, not the child's text.

- [ ] **Step 6: Run them to see them fail** — `npm test -w libs/ui`, FAIL.

- [ ] **Step 7: Implement `createRuntimeConfig`, `RuntimeConfigGate` (`"use client"`) and `GateView`; export them**

The gate starts `"ready"` when `get()` already succeeds, else `"loading"` and calls `load()` in an effect. `GateView`
centres `<Muted>Loading…</Muted>` as the UI's `AuthGate` centres "Signing in…", and shows
`<Banner message="Can't load this install's settings" actionLabel="Try again" onAction={() => window.location.reload()} />`
on failure. A failed `load()` forgets its promise so a later one fetches again.

- [ ] **Step 8: Run the workspace's checks** — `npm run lint -w libs/ui && npm test -w libs/ui`, PASS.

- [ ] **Step 9: Commit**

```bash
git commit -s libs/ui -m "feat(ui): the shared reading, checking and serving of a web image's run-time settings"
```

### Task 2: The AIsolate UI reads its addresses at start

**After:** Task 1

**Files:**
- Create: `apps/frontend/src/lib/config.ts`, `apps/frontend/src/app/api/config/route.ts`,
  `apps/frontend/src/instrumentation.ts`, `apps/frontend/src/components/ConfigGate.tsx`,
  `apps/frontend/src/lib/__tests__/config.fixture.ts`
- Modify: `apps/frontend/src/lib/env.ts`, `apps/frontend/src/app/layout.tsx`, `apps/frontend/.env.example`,
  `libs/ui/src/index.ts` and `libs/ui/src/lib/env.ts` (remove `required`, now unused), and the nine tests that call
  `vi.stubEnv("NEXT_PUBLIC_…")`: `lib/__tests__/{review,auth,api,scope,audit,useOverview}.test.ts`,
  `components/__tests__/{GatewayForm,Audit,Openings}.test.ts`
- Test: `apps/frontend/src/lib/__tests__/config.test.ts`, `apps/frontend/src/app/api/config/__tests__/route.test.ts`,
  `apps/frontend/src/components/__tests__/ConfigGate.test.ts`, `apps/frontend/src/__tests__/inlining.test.ts`

**Interfaces:**
- Consumes: Task 1's `configReader`, `notSet`, `configResponse`, `failStartOn`, `createRuntimeConfig`,
  `RuntimeConfigGate`.
- Produces:
  - `type UiConfig = { backendUrl: string; oidcAuthority: string; oidcClientId: string; traceUrl: string | null; chatUrl: string | null; docsUrl: string; sourceUrl: string }`
  - `readUiConfig(env: Env): UiConfig`, `parseUiConfig(json: unknown): UiConfig` (throws
    `"/api/config answered an unexpected shape"`)
  - `runtime: RuntimeConfig<UiConfig>` exported from `env.ts`; `env`'s getters unchanged in name and type
    (`aisolateUrl` is `backendUrl`; `traceUrl` and `chatUrl` are `undefined` when `null`)
  - `testConfig(overrides?: Partial<UiConfig>): UiConfig` for tests, `backendUrl` `"http://backend.test"`,
    `oidcAuthority` `"http://idp.test/realms/aisolate"`, the rest the defaults.

`readUiConfig` reads with `configReader(env, "AISOLATE_UI_ALLOW_HTTP")`: `AISOLATE_UI_BACKEND_URL` and
`AISOLATE_UI_OIDC_AUTHORITY` as `base`, required (`notSet` with `NEXT_PUBLIC_AISOLATE_URL`,
`NEXT_PUBLIC_OIDC_AUTHORITY`); `AISOLATE_UI_OIDC_CLIENT_ID` as `text`, default `aisolate-ui`;
`AISOLATE_UI_TRACE_URL` with `placeholder: "{trace_id}"`; `AISOLATE_UI_CHAT_URL` as `base`; `AISOLATE_UI_DOCS_URL`
default `https://aisolate.ai/docs`; `AISOLATE_UI_SOURCE_URL` default `https://github.com/reportix/aisolate`.

- [ ] **Step 1: Write the failing tests**

`config.test.ts`:
- `givenEveryVariable_whenRead_thenEachValue`: a full environment gives the exact `UiConfig`.
- `givenOnlyTheRequired_whenRead_thenTheDefaults`: client id `aisolate-ui`, docs and source the defaults, trace and
  chat `null`.
- `givenEmptyOptionals_whenRead_thenTheDefaults`: every optional variable `""` gives the same as unset.
- `givenARequiredVariableMissing_whenRead_thenItsBuildArgumentIsNamed` (`it.each` over the two).
- `givenAMalformedAnswer_whenParsed_thenRefused`: `null`, `{}`, `{ backendUrl: 1, … }` throw.

`route.test.ts`, with `vi.mock("next/server", …)` making `connection` resolve and the variables stubbed:
- `givenARequestNamingOtherValues_whenAnswered_thenOnlyTheEnvironmentsValues`: `GET` called with a `Request` for
  `/api/config?backendUrl=https://evil.test` carrying `Host`, `X-Forwarded-Host` and `Cookie` all naming `evil.test`
  answers JSON equal to `readUiConfig(process.env)`, and its text has no `evil`.
- `givenAnyRequest_whenAnswered_thenNotCached`: `Cache-Control` is `no-store`.

`ConfigGate.test.ts`:
- `givenNoConfig_whenTheSignInGateIsInside_thenNoSignInStarts`: `ConfigGate` around `AuthGate` renders `Loading…`
  and not `Signing in…`; and with `runtime.set(undefined)`, `userManager()` throws.

`inlining.test.ts`:
- `givenTheSources_whenRead_thenNoneReadsANextPublicVariable`: no file under `apps/frontend/src` or `libs/ui/src`
  matches `/process\.env(\.|\[\s*["'])NEXT_PUBLIC_/`.

- [ ] **Step 2: Run them to see them fail** — `npm test -w apps/frontend`, FAIL.

- [ ] **Step 3: Implement**

`config.ts` as above. `route.ts`: `export async function GET(): Promise<Response>` awaits `connection()` then answers
`configResponse(readUiConfig(process.env))`. `instrumentation.ts`: `register()` returns unless
`process.env.NEXT_RUNTIME === "nodejs"`, then `failStartOn(() => readUiConfig(process.env))` (import both inside it).
`ConfigGate.tsx` (`"use client"`) renders `RuntimeConfigGate` with `runtime`; `layout.tsx` wraps `{children}` in it
inside `<body>`. `env.ts` reads `runtime.get()`. Replace each `vi.stubEnv("NEXT_PUBLIC_AISOLATE_URL", X)` with
`runtime.set(testConfig({ backendUrl: X }))` (the OIDC pair likewise) and `vi.unstubAllEnvs()` with
`runtime.set(undefined)`. `.env.example` names the seven variables of spec §5 and `AISOLATE_UI_ALLOW_HTTP=true`, with
the compose stack's `http://localhost` values it holds today.

Before writing the route and `instrumentation.ts`, read `node_modules/next/dist/docs/01-app/03-api-reference/03-file-conventions/{route,instrumentation}.md`
(the workspace's `AGENTS.md` asks for it).

- [ ] **Step 4: Run the workspace's gate**

Run: `npm run lint -w apps/frontend && npm test -w apps/frontend && npm run build -w apps/frontend` — Expected: PASS,
and the build lists `/api/config` as dynamic (`ƒ`), not static.

- [ ] **Step 5: Commit** — `git commit -s apps/frontend libs/ui -m "feat(frontend): the AIsolate UI reads its addresses when its server starts"`

### Task 3: The chat reads its addresses at start

**After:** Task 1

**Files:**
- Create: `apps/chat/src/lib/config.ts`, `apps/chat/src/app/api/config/route.ts`, `apps/chat/src/instrumentation.ts`,
  `apps/chat/src/components/ConfigGate.tsx`
- Modify: `apps/chat/src/lib/env.ts`, `apps/chat/src/lib/settings.ts`, `apps/chat/src/app/layout.tsx`,
  `apps/chat/src/app/api/aisolate/register/route.ts`, `apps/chat/.env.example`,
  `apps/chat/src/lib/__tests__/settings.test.ts`, `apps/chat/src/app/api/aisolate/register/__tests__/route.test.ts`
- Test: `apps/chat/src/lib/__tests__/config.test.ts`, `apps/chat/src/app/api/config/__tests__/route.test.ts`,
  `apps/chat/src/__tests__/inlining.test.ts`

**Interfaces:**
- Consumes: Task 1, as Task 2 does.
- Produces: `type ChatConfig = { releaseUrl: string; airlockId: string | null }`, `readChatConfig(env: Env): ChatConfig`,
  `parseChatConfig(json: unknown): ChatConfig`, `runtime: RuntimeConfig<ChatConfig>` from `env.ts` (`env.aisolateUrl`
  is `releaseUrl`, `env.airlockId` is `airlockId ?? ""`), and `AIRLOCK_ID` moved from `settings.ts` to `config.ts`.

`readChatConfig` reads with `configReader(env, "AISOLATE_CHAT_ALLOW_HTTP")`: `AISOLATE_CHAT_RELEASE_URL` as `base`,
required (`notSet` with `NEXT_PUBLIC_AISOLATE_URL`); `AISOLATE_CHAT_AIRLOCK_ID` as `text`, refused unless it matches
`AIRLOCK_ID`, with the rule `must be an airlock id: a-z, 0-9 and -, starting with a letter, 2 to 41 characters`.

- [ ] **Step 1: Write the failing tests**

`config.test.ts`: `givenBothVariables_whenRead_thenEachValue`; `givenNoAirlock_whenRead_thenNull` (absent and `""`);
`givenNoReleaseUrl_whenRead_thenItsBuildArgumentIsNamed`; `givenAMalformedAirlockId_whenRead_thenRefused`
(`it.each` over `"Acme"`, `"a"`, `"acme_hr"`, `"acme-hr-"`). The route test and the inlining test as Task 2's, for
`apps/chat/src`. `register/__tests__/route.test.ts`: stub `AISOLATE_CHAT_RELEASE_URL` instead of
`NEXT_PUBLIC_AISOLATE_URL`; its case without a URL still answers 500 `This chat has no AIsolate URL`.
`settings.test.ts`: `runtime.set(...)` instead of `vi.stubEnv`.

- [ ] **Step 2: Run them to see them fail** — `npm test -w apps/chat`, FAIL.

- [ ] **Step 3: Implement**

As Task 2. The registration route reads `readChatConfig(process.env).releaseUrl`, and a `ConfigError` answers its
existing 500. `settings.ts`'s `serverSnapshot` becomes lazy (`??=` in `getServerSnapshot`), since `defaultSettings()`
at import would read the store before the gate filled it.

- [ ] **Step 4: Run the workspace's gate** — `npm run lint -w apps/chat && npm test -w apps/chat && npm run build -w apps/chat`,
PASS, `/api/config` dynamic.

- [ ] **Step 5: Commit** — `git commit -s apps/chat -m "feat(chat): the chat reads the release's address when its server starts"`

### Task 4: The images are built once and published with the rest

**After:** Task 2, Task 3

**Files:**
- Create: `scripts/web-config-check.mjs`
- Modify: `apps/frontend/Dockerfile`, `apps/chat/Dockerfile`, `scripts/publish-images.sh`, `.gitlab-ci.yml`
  (`image_names`, the header comment, `web-check`)

**Interfaces:**
- Consumes: the variables and the route of Tasks 2 and 3.

`web-config-check.mjs` (Node 24, no dependency), for the UI and the chat in turn, each from
`apps/<dir>/.next/standalone/apps/<dir>/server.js` with `HOSTNAME=127.0.0.1` and a free `PORT`:
1. starts it with environment A, polls `GET /api/config` until it answers 200, checks the body equals A's expected
   values and `Cache-Control` is `no-store`, stops it;
2. the same with environment B, whose every value differs from A's: nothing was frozen at build;
3. starts it with the required URL `ftp://user:hunter2@bad.example.com`, polls `GET /` until the process exits, and
   expects exit code 1 within 30 s, the variable's name on stderr and neither `hunter2` nor `bad.example.com`.
It prints one `PASS`/`FAIL` line per case and exits 1 on the first failure.

- [ ] **Step 1: Write `scripts/web-config-check.mjs` and run it before the Dockerfiles change**

Run: `npm run build && node scripts/web-config-check.mjs` — Expected: PASS on all six cases (Tasks 2 and 3 already
read the variables). If case 3 never exits, `register()` is not run at start: stop and report, since spec §3.3 rests on it.

- [ ] **Step 2: Change the build**

Both Dockerfiles lose their `ARG`s and the `NEXT_PUBLIC_*` `ENV`s (keep `NEXT_TELEMETRY_DISABLED=1`); their header
comment says the image is the same for every install and reads its addresses from the pod (`AISOLATE_UI_*`,
`AISOLATE_CHAT_*`). `publish-images.sh` builds
`docker build -t "$registry/ui:$version" -f apps/frontend/Dockerfile .` and
`docker build -t "$registry/chat:$version" -f apps/chat/Dockerfile .`, pushes them with the rest, and its header no
longer excludes the web images. `.gitlab-ci.yml`: `image_names` adds
`docker-${PUBLISH_CHANNEL}.sonatype.reportix.com/aisolate/ui` and `…/aisolate/chat`; the header says nine images and
drops "The UI and the chat bake…"; `web-check` runs `node scripts/web-config-check.mjs` after `npm run build`.

- [ ] **Step 3: Build both images**

Run: `docker build -t aisolate/ui:local -f apps/frontend/Dockerfile . && docker build -t aisolate/chat:local -f apps/chat/Dockerfile .`
then `docker run -d -p 3999:3000 -e AISOLATE_UI_OIDC_AUTHORITY=https://idp.example.com/realms/aisolate aisolate/ui:local`
and, if Step 1 found that `register()` waits for a first request, `curl -s localhost:3999/` — Expected: both build; the
container exits 1 and its log has
`AIsolate: AISOLATE_UI_BACKEND_URL is not set (it replaces the build argument NEXT_PUBLIC_AISOLATE_URL)`.

- [ ] **Step 4: Run the whole web gate** — `npm run lint && npm run format && npm test && npm run build && node scripts/web-config-check.mjs`, PASS.

- [ ] **Step 5: Commit** — `git commit -s apps/frontend/Dockerfile apps/chat/Dockerfile scripts .gitlab-ci.yml -m "build: publish the AIsolate UI and the chat with the other images"`

### Task 5: The product's pages, the release notes and the version

**After:** Task 4

**Files:**
- Modify: `docs/configuration.md` ("Clients"), `docs/install.md` ("Install the chart", "Builders", "Upgrade"),
  `docs/release.md` ("How AIsolate itself is released"), `docs/design-decisions.md`, `docs/security.md`,
  `apps/frontend/README.md`, `apps/chat/README.md`, `README.md`, `gradle.properties`
- Create: `docs/releases/0.1.59.md` (the version `gradle.properties` holds after the bump)

- [ ] **Step 1: Write the pages from spec §§3, 5, 7 and 9**
  - "Clients": the table of spec §5 (variable, what it is, required, default), the rules of §3.4, that a bad value
    stops the pod naming the variable, and the chart value that sets each (§6).
  - "Install the chart": the chart pins every AIsolate image, the UI's and the chat's included, by tag (not "by
    digest"); nothing to build. "Builders": Try it opens the chart's chat with `platform.chat.enabled`, or
    `platform.frontend.chatUrl`. "Upgrade": spec §7's two cases and the move of each build argument to its value.
  - `release.md`: nine images, `ui` and `chat` among them; the sentence that they are not published goes.
  - `design-decisions.md`: "## The web images take their addresses at start", a **Decision.** paragraph from spec §1:
    the values are public, building them in protected nothing the Deployment does not already decide, and it made
    every install run images the release had not built or scanned.
  - `security.md`: one paragraph where the AIsolate UI's headers are described: the settings come from the pod's
    environment alone, are checked at start, served same-origin as JSON with `no-store`, and are public.
  - The READMEs: the new variable names, `.env.local` for `next dev`, `docker build` without build arguments; the root
    README no longer says the UI's image is built by the install.
  - `docs/releases/0.1.59.md` in 0.1.58's shape: the highlight, the downloads table, nine images, and "Upgrading" with
    spec §7.
- [ ] **Step 2: Bump `version=` to 0.1.59** (or above `main`'s, if `main` moved).
- [ ] **Step 3: Check that no page names a `NEXT_PUBLIC_` variable as current**

Run: `grep -rn "NEXT_PUBLIC" README.md docs apps/*/README.md apps/*/.env.example | grep -v "docs/superpowers\|docs/releases/0.1.5[0-8]"`
— Expected: only the "Upgrade" text and the release notes, which name them as replaced.

- [ ] **Step 4: Commit** — `git commit -s docs README.md apps/frontend/README.md apps/chat/README.md gradle.properties -m "docs: the web images read their addresses from the pod, and the chart sets them"`

### Task 6: The chart configures and pins the two images

**Files** (in `/home/federico/reportix/aisolate/charts/aisolate`):
- Modify: `chart/templates/_helpers.tpl` (`aisolate.web`, a new `aisolate.identity.operators.issuer`),
  `chart/templates/platform/backend/deployment.yaml` (`AISOLATE_ISSUER_URI` through the new helper),
  `chart/templates/platform/frontend/deployment.yaml`, `chart/templates/platform/chat/deployment.yaml`,
  `chart/values.yaml`, `chart/Chart.yaml` (`version` 0.2.28, or above `main`'s), `tests/chart/digests.yaml`,
  `tests/chart/values/full.yaml` (its header comment; its two image digests move to `digests.yaml`),
  `tests/chart/verify-render-invariants.sh`, `README.md`, `CONTRIBUTING.md`
- Regenerate: `chart/README.md`, `chart/values.schema.json`, `tests/chart/expected-results/`

**Interfaces:**
- Produces: `aisolate.identity.operators.issuer`, the operators' issuer as the backend has it today
  (`operators.issuerUri` helper, else `aisolate.identity.issuerUri`); `aisolate.web` takes `"env"`, a list of
  `{name, value}` rendered as the container's `env` when not empty.

Values (each with its `## @param` line):

| Key | Default | `@param` text |
|---|---|---|
| `platform.frontend.oidcClientId` | `aisolate-ui` | The AIsolate UI's client at the operators' identity provider (AISOLATE_UI_OIDC_CLIENT_ID) |
| `platform.frontend.traceUrl` | `""` | A trace viewer's address with {trace_id} in it, for an audit event's View trace; empty: no link |
| `platform.frontend.chatUrl` | `""` | Where a built version's Try it opens; empty: the chart's chat (platform.chat.enabled), else a row offers its endpoint to copy |
| `platform.frontend.docsUrl` | `""` | The Help menu's Documentation; empty: the docs on aisolate.ai |
| `platform.frontend.sourceUrl` | `""` | The Help menu's Source (AGPL-3.0 section 13); empty: AIsolate's repository; a fork's install names its own |
| `platform.chat.airlockId` | `""` | The airlock the chat preselects; empty: the person picks one |

The image blocks of `platform.frontend` and `platform.chat` take the controller's shape: `registry` and `tag` equal to
`platform.controller.image`'s on the branch's `main` (today `docker-public.sonatype.reportix.com` and `"0.1.58"`),
`digest: ""`. Their `@param` lines follow the seven's, without "app": for the tag, `AIsolate UI image tag: the deploy
flow keeps it at AIsolate's newest main (docker-internal, <version>-<sha10>) and a release promotes it to the release's
version` (the chat's likewise); for the registry, `… image registry; the default is the public one, whose image the
chart pins by tag`. The readiness probe stays `/` (spec §4).

The UI's environment: `AISOLATE_UI_BACKEND_URL` `<scheme>://<platform.backend.host>`, `AISOLATE_UI_OIDC_AUTHORITY`
the new helper, `AISOLATE_UI_OIDC_CLIENT_ID`, then `AISOLATE_UI_TRACE_URL`, `AISOLATE_UI_DOCS_URL`,
`AISOLATE_UI_SOURCE_URL` when set, `AISOLATE_UI_CHAT_URL` from `chatUrl`, else `<scheme>://<platform.chat.host>` with
`platform.chat.enabled`, else absent. The chat's: `AISOLATE_CHAT_RELEASE_URL` `platform.ingress.publicUrl`,
`AISOLATE_CHAT_AIRLOCK_ID` when set. Both: `…_ALLOW_HTTP: "true"` exactly when `aisolate.scheme` is `http`.

- [ ] **Step 1: Write the failing invariants** (one `echo` heading, then each check `|| fail "…"`), with
  `webenv() { yq -N "select(.kind == \"Deployment\" and .metadata.name == \"$1\") | .spec.template.spec.containers[0].env[]? | select(.name == \"$2\") | .value"; }`:
  - in `$ui`, `$full` and a render with no operators' provider of its own: `AISOLATE_UI_OIDC_AUTHORITY` equals the
    backend's `AISOLATE_ISSUER_URI` (the existing `issuer` function), and is not empty;
  - `AISOLATE_UI_BACKEND_URL` is `https://api.aisolate.example.com` in `$ui`;
  - `AISOLATE_UI_CHAT_URL` is `https://chat.example.com` in `$full`, absent in `$ui`, and
    `https://chat.elsewhere.example.com` with `--set platform.frontend.chatUrl=https://chat.elsewhere.example.com`,
    with and without the chat;
  - `AISOLATE_CHAT_RELEASE_URL` is the render's `platform.ingress.publicUrl`; `AISOLATE_CHAT_AIRLOCK_ID` absent by
    default and `acme-hr` with `--set platform.chat.airlockId=acme-hr`;
  - with `--set platform.ingress.publicUrl=http://aisolate.example.com` both `…_ALLOW_HTTP` are `"true"`; in `$full`
    (https) neither is present;
  - in `chart/values.yaml`, `platform.frontend.image` and `platform.chat.image` have the controller's `registry` and
    `tag` and the repositories `aisolate/ui` and `aisolate/chat` (so `release-deploy` finds them);
  - the UI's NetworkPolicy still has `egress: []` (existing check; leave it).
- [ ] **Step 2: Run them to see them fail** — `tests/chart/verify-render-invariants.sh`, FAIL on the first new check.
- [ ] **Step 3: Implement the helpers, values and templates; move the two digests to `digests.yaml`** (registry
  `docker-public.sonatype.reportix.com` and digests `e…`/`f…`, as for the seven); update the comment in
  `chat/deployment.yaml`, the "Images" and "Ingresses" bullets and "Never edit the seven image pins" (nine) in
  `README.md`, and `CONTRIBUTING.md`'s image convention (the UI's and the chat's are pinned like the rest).
- [ ] **Step 4: Regenerate and read the goldens' diff**

Run: `README_GENERATOR_BIN=<wrapper> tests/chart/regenerate.sh && git diff --stat tests/chart/expected-results`
— Expected: the `ui` and `chat` Deployments gain `env`; the backend's `AISOLATE_ISSUER_URI` is unchanged in every
golden.

- [ ] **Step 5: Run the chart's gate** — `README_GENERATOR_BIN=<wrapper> tests/chart/test.sh`, `chart tests passed`.
- [ ] **Step 6: Commit** — `git commit -s chart tests README.md CONTRIBUTING.md -m "feat(chart): the AIsolate UI and the chat take their addresses from the chart, and their images are pinned like the rest"`

### Task 7: A local install with only hosts set

**After:** Task 4, Task 6

Not committed: a check, recorded in the product's merge request.

- [ ] **Step 1: Build the cluster**

A new kind cluster (the memory note *Cluster checks run on kind* has what it needs): ingress-nginx, the namespace
labelled restricted, the product's `crds/` applied server-side, and the images built from the product's branch and
`kind load`ed: `backend`, `controller`, `airlock`, `tool-server`, `keycloak`, and `ui` / `chat` from Task 4 step 3.
The chart from its branch with `allowTags: true`, `headless: false`, `platform.chat.enabled: true`,
`platform.keycloak.enabled: true`, `platform.ingress.publicUrl: http://<host>` and the hosts of the backend, the UI,
the chat and Keycloak, each image's `registry: ""`, `repository: aisolate/<name>`, `tag: local`, and the chat's
`hostAliases` for hosts the cluster's DNS does not resolve. No `AISOLATE_*` variable and no web image value beyond
those.

- [ ] **Step 2: Check the settings each pod serves**

Through the ingress, as a browser reads them: `curl -s http://<ui host>/api/config` and `http://<chat host>/api/config` — Expected: the backend's, the operators'
realm's and the chat's URLs as the chart derived them; `cache-control: no-store`.

- [ ] **Step 3: Sign in and Try it**

With headless Playwright (memory note *Demo UI check without the browser extension*): the UI's host redirects to
`…/realms/aisolate/protocol/openid-connect/auth`, the operators' realm; sign in as the demo admin. Build a draft as
`scripts/e2e-builders.sh`'s first steps do, on a space of its own, with the stub model server of the chart's
`tests/e2e/run.sh` as the version's LLM (its host mapped in `platform.egress.hosts`), so the draft runs. On the airlock's page the draft's row shows Try it,
whose `href` is `http://<chat host>/?airlock=<id>&version=<draft>`; opening it and signing in at the users' realm
shows that version selected in the chat.

- [ ] **Step 4: Record the result and tear down** — the commands and the outcome as a note on the product's merge
  request; delete the cluster.

### Task 8: The merge requests

**After:** Task 5, Task 6, Task 7

- [ ] **Step 1: The chart's merge request.** Push `feat/web-runtime-config`, open it against `main` from the chart's
  checkout (`glab mr create`), title `feat(chart): the AIsolate UI and the chat take their addresses from the chart`,
  its description: spec §6 and §8, that it merges before the product's, and that until then the default UI and chat
  tags name images not yet published. Wait for a green pipeline.
- [ ] **Step 2: The product's merge request.** Push, open it from the product's checkout, title
  `feat: the AIsolate UI and the chat take their addresses from the pod`, its description: the spec's link, the
  upgrade (spec §7), Task 7's result, and that it merges after the chart's (link). Register the plan's link with
  `cm progress plan link --mr <url>`. Wait for a green pipeline.
- [ ] **Step 3: Ask Federico Cavalieri to merge, the chart's first.** Merge nothing unasked.
- [ ] **Step 4: After the product merges,** check its `main` pipeline: `publish-internal` lists nine images and
  `release-deploy` pins all nine on the chart's `next`; the chart's auto-merged merge request shows
  `aisolate/ui` and `aisolate/chat` at `docker-internal.sonatype.reportix.com`, `<version>-<sha10>`.
