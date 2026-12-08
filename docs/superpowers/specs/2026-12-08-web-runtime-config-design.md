# The web images take their addresses at start: design

- **Date:** 2026-12-08
- **Status:** approved by Federico Cavalieri on 2026-12-08, the chart's merge request merging first; built by
  [the plan](../plans/2026-12-08-web-runtime-config.md)
- **Related:** [Configuration, Clients](../../configuration.md#clients); [Install, Install the chart](../../install.md#install-the-chart);
  the chart `aisolate/charts/aisolate` (`chart/templates/_helpers.tpl`, `aisolate.web`); handoff H75 (the demo's Try it)

## 1. Problem

The AIsolate UI and the sample chat read their addresses as `NEXT_PUBLIC_*` variables, which Next inlines into the
JavaScript at `next build`. Every install therefore builds its own two images with its hosts in them:

- a customer cannot run the images the release pipeline built and scanned;
- the chart cannot install a working UI or chat by itself (`platform.frontend.image.registry` and
  `platform.chat.image.registry` are empty);
- changing one address is a rebuild: the demo needed a new UI image only to set `NEXT_PUBLIC_CHAT_URL`.

Nothing records a reason for building them in: it dates from the UI's first commit (`b452f60b`) and is how Next treats
`NEXT_PUBLIC_*`. It is not a security measure. The values are public addresses and a public client id, which the
browser receives either way. The one thing an image digest fixes is which identity provider the browser signs in at,
but whoever can change the UI's Deployment can change its image too, so the trust boundary is the same. Building in
costs supply-chain safety instead: installs run images nobody scanned.

## 2. Goals and non-goals

**Goals**

- Both images read every address from the pod's environment at start; nothing install-specific is in an image.
- The release pipeline publishes `aisolate/ui` and `aisolate/chat` like the other seven, and the chart pins them.
- A chart render with only hosts set gives a UI that signs in at the operators' provider and whose **Try it** opens
  the chart's chat.
- The values stay safe on the new path: from the pod's environment only, validated at start, served same-origin as
  JSON, never cached across installs, known before the first sign-in redirect.

**Non-goals**

- Moving the hetzner demo onto the published images (a later part, once a release and a chart carry this).
- Any other change to the UI or the chat: what they show and how they sign in stay as they are.

## 3. Decisions

| # | Decision | Chosen |
|---|---|---|
| 1 | How the browser gets the values | A same-origin JSON route of each image's own Node server, `GET /api/config`, fetched once before anything else renders. Not an inline `<script>`, and not props from a server component: the pages stay static, identical in every install, and carry no install's values |
| 2 | Where the values come from | `process.env` of the pod, read on the server under names without `NEXT_PUBLIC_`, which Next never inlines. The route takes no input: no query string, header, cookie or body reaches the values |
| 3 | When a value is checked | At the server's start, in `instrumentation.ts`'s `register()`, which Next runs once before it serves (never during `next build`). A missing required value or a malformed one logs the variable's name and the rule it breaks, never the value (as the backend does for its own URLs), and exits 1: the pod does not start. Nothing is dropped in silence: a value that is set is meant |
| 4 | The URL rules | Each value parses as a URL with a host, no user or password, scheme `https:`; `http:` only when `AISOLATE_UI_ALLOW_HTTP` / `AISOLATE_CHAT_ALLOW_HTTP` is `true`. The addresses the code joins paths to (backend, authority, chat, source, release) carry no query or fragment, and lose a trailing `/`. The trace URL contains `{trace_id}` and is a valid URL with it replaced. The scheme rule also keeps `javascript:` out of the Help menu's links |
| 5 | Caching | `Cache-Control: no-store` on the route, and the route runs per request, never at build: `GET` awaits `connection()` (`next/server`), which holds whether or not Cache Components is ever turned on, where `dynamic = "force-dynamic"` would not |
| 6 | Sign-in before the values | Cannot happen: a gate at the root layout renders its children, the sign-in gate and `/callback` included, only once the values are in; the code that builds the OIDC client reads them from a store the gate fills first and throws if it is empty |
| 7 | Images built the old way | Not kept. The Dockerfiles lose their `ARG`s; a `--build-arg NEXT_PUBLIC_…` has no effect and a pod without the new variables fails at start, naming the variable and the build argument it replaces. An image built from 0.1.58 or older keeps its built-in values under the new chart, which it ignores (§7) |
| 8 | Pinning | As the seven: by tag, written by `release-deploy` and promoted by `chart-prepare-release`; `digest` stays the installer's choice and wins. The chart does not pin the seven by digest today (`allowTags: true`, digests empty), whatever `docs/install.md` says; that sentence is corrected |
| 9 | Order of the merges | The chart's merge request merges first, then the product's (§8) |

## 4. The mechanism

Both images, the same shape:

- `src/lib/config.ts` (server only): `readConfig(env)`, a pure function from an environment to the values, applying §3's
  rules and throwing an error that names the variable. It reads the environment on each call: a few URL parses.
- `src/instrumentation.ts`: `register()` calls it on the Node runtime; on an error it logs and exits 1.
- `src/app/api/config/route.ts`: `GET()` answers `readConfig(process.env)` as JSON with `Cache-Control: no-store`.
- A client gate at the root layout (`RuntimeConfigGate`, shared in `libs/ui`): fetches `/api/config` once (one
  promise for the page), checks the answer's shape, fills the store, then renders its children. Until then it shows
  the same quiet "Loading…" the sign-in gate shows; a failed fetch shows a banner with **Try again**.
- `src/lib/env.ts` keeps its name and its getters, so the code that reads `env.aisolateUrl` does not change; the
  getters read the store instead of `process.env.NEXT_PUBLIC_*`. Tests set the store instead of `vi.stubEnv`.
- The chat's registration route (`/api/aisolate/register`) reads the release URL from `readConfig` on the server, as
  it read the inlined value before.

The readiness probe stays `/`, a static page: under the new chart an image built from 0.1.58 or older, which has no
`/api/config`, must still become ready.

## 5. The pods' variables

| Image | Variable | Replaces | Required | Default in the image |
|---|---|---|---|---|
| UI | `AISOLATE_UI_BACKEND_URL` | `NEXT_PUBLIC_AISOLATE_URL` | yes | |
| UI | `AISOLATE_UI_OIDC_AUTHORITY` | `NEXT_PUBLIC_OIDC_AUTHORITY` | yes | |
| UI | `AISOLATE_UI_OIDC_CLIENT_ID` | `NEXT_PUBLIC_OIDC_CLIENT_ID` | no | `aisolate-ui` |
| UI | `AISOLATE_UI_TRACE_URL` | `NEXT_PUBLIC_TRACE_URL` | no | none: no View trace link |
| UI | `AISOLATE_UI_CHAT_URL` | `NEXT_PUBLIC_CHAT_URL` | no | none: a built version's row offers Copy endpoint |
| UI | `AISOLATE_UI_DOCS_URL` | `NEXT_PUBLIC_AISOLATE_DOCS_URL` | no | `https://aisolate.ai/docs` |
| UI | `AISOLATE_UI_SOURCE_URL` | `NEXT_PUBLIC_AISOLATE_SOURCE_URL` | no | `https://github.com/reportix/aisolate` |
| UI | `AISOLATE_UI_ALLOW_HTTP` | (new) | no | `false` |
| chat | `AISOLATE_CHAT_RELEASE_URL` | `NEXT_PUBLIC_AISOLATE_URL` | yes | |
| chat | `AISOLATE_CHAT_AIRLOCK_ID` | `NEXT_PUBLIC_AISOLATE_AIRLOCK_ID` | no | none: the person picks one |
| chat | `AISOLATE_CHAT_ALLOW_HTTP` | (new) | no | `false` |

The source link keeps its default in the code: a fork changes it in its source, as AGPL-3.0 section 13 asks, or the
install sets `AISOLATE_UI_SOURCE_URL`. `.env.example` of each image names the new variables, with
`…_ALLOW_HTTP=true` for the compose stack's `http://localhost` hosts; `next dev` reads `.env.local` on its server as
before. A test fails when any source under `apps/frontend/src`, `apps/chat/src` or `libs/ui/src` reads a
`NEXT_PUBLIC_` variable, so inlining cannot come back by accident.

## 6. The chart

New values, each with its `## @param` line; the rest is derived from what the chart already knows.

| Value | Default | Renders |
|---|---|---|
| (none) | | `AISOLATE_UI_BACKEND_URL`: `<scheme>://<platform.backend.host>` |
| (none) | | `AISOLATE_UI_OIDC_AUTHORITY`: the issuer the backend trusts for operators, through one helper the backend's `AISOLATE_ISSUER_URI` uses too, so the two cannot differ |
| `platform.frontend.oidcClientId` | `aisolate-ui` | `AISOLATE_UI_OIDC_CLIENT_ID` |
| `platform.frontend.traceUrl` | `""` | `AISOLATE_UI_TRACE_URL` when set |
| `platform.frontend.chatUrl` | `""` | `AISOLATE_UI_CHAT_URL`: this value, else `<scheme>://<platform.chat.host>` when `platform.chat.enabled`, else nothing |
| `platform.frontend.docsUrl`, `.sourceUrl` | `""` | `AISOLATE_UI_DOCS_URL`, `AISOLATE_UI_SOURCE_URL` when set |
| `platform.chat.airlockId` | `""` | `AISOLATE_CHAT_AIRLOCK_ID` when set |
| (none) | | `AISOLATE_CHAT_RELEASE_URL`: `platform.ingress.publicUrl` |
| (none) | | `…_ALLOW_HTTP: "true"` when `platform.ingress.publicUrl` is `http://`, the scheme the chart serves every host on |

The backend URL, the authority and the release URL take no value of their own: each must be what the chart already
serves or trusts, and a second place to set it could only disagree. `aisolate.web` takes an `env` list.

The image blocks become the seven's: `registry: docker-public.sonatype.reportix.com`, `repository: aisolate/ui` and
`aisolate/chat`, `tag` the release's version, `digest: ""`. `release-deploy` matches an entry by registry and
repository (the four Sonatype channels count as one), so it needs that registry there to find them. The UI's
NetworkPolicy keeps `egress: []`: the route reads only the environment.

## 7. The pipeline, and what an install sees

- `.gitlab-ci.yml`'s `image_names` adds `aisolate/ui` and `aisolate/chat`; `scripts/publish-images.sh` builds them from
  the repository root (`-f apps/frontend/Dockerfile`, `-f apps/chat/Dockerfile`) and pushes them with the rest. The
  fleet's scan covers the two Node images from then on.
- **An install that builds its own images and keeps doing so** keeps working under the new chart: an image from 0.1.58
  or older ignores the new variables and keeps what it was built with. An image built from the new source ignores
  build arguments and takes the chart's values.
- **An upgrade onto the published images:** drop `platform.frontend.image` and `platform.chat.image` from the values,
  and move what was a build argument and is not derived: a trace viewer to `platform.frontend.traceUrl`, a client id
  other than `aisolate-ui` to `platform.frontend.oidcClientId`, a chat outside the chart to `platform.frontend.chatUrl`,
  a docs or source link to `docsUrl` / `sourceUrl`, a preselected airlock to `platform.chat.airlockId`. The backend's
  URL and the operators' provider come from the hosts: check they are the ones the old image was built with.
- **Without the chart** (`docker run`): the variables of §5.

## 8. Order of the merges

`release-deploy` fails the whole deploy when one of its images matches no entry in the chart's values. If the product
merged first, its first `main` pipeline would publish nine images and pin none, the seven included, until the chart
caught up and `release-deploy-manual` ran. So:

1. The chart's merge request merges first. It changes nothing for an install that builds its own images; until the
   product merges, the chart's default UI and chat tags name images that do not exist yet, as its empty registry
   names none today. `chart_image_gate` refuses to release the chart in that state.
2. The product's merge request merges next. Its `release-deploy` pins all nine on the chart's `next`, merged to `main`.
3. A release (Federico Cavalieri's call) publishes the nine on `docker-public`; `chart-prepare-release` promotes them.

## 9. Documentation

- `docs/configuration.md` "Clients": the variables of §5, the rules of §3, and the chart values that set them.
- `docs/install.md` "Install the chart" (the chart pins every AIsolate image, the UI's and the chat's included, by tag;
  no image to build), "Builders" (Try it opens the chart's chat when `platform.chat.enabled`, or
  `platform.frontend.chatUrl`), "Upgrade" (§7's two cases).
- `docs/release.md` and the release notes of the version this merges as: nine images.
- `docs/design-decisions.md`: a new entry, "The web images take their addresses at start", with §1's reasoning.
- `docs/security.md`: a short paragraph on the route's properties (environment only, checked at start, no-store,
  public values).
- `apps/frontend/README.md`, `apps/chat/README.md`, their `.env.example`, the root `README.md`, the comments in
  `.gitlab-ci.yml`, `scripts/publish-images.sh` and both Dockerfiles.
- The chart: `README.md` ("Values you will set": Images, Ingresses), `CONTRIBUTING.md` (the image convention),
  `chart/values.yaml`'s `@param` lines and the generated `chart/README.md` and `values.schema.json`, the comment in
  `templates/platform/chat/deployment.yaml`.

## 10. Tests and verification

- **Unit (vitest, both images):** `readConfig` refuses each malformed value with the variable named and the value
  absent from the message (no scheme, `ftp:`, `javascript:`, `http:` without `…_ALLOW_HTTP`, a user in the URL, a
  query on the backend URL, a trace URL without `{trace_id}`, a missing required value); accepts the defaults; trims a
  trailing `/`. The route's `GET` answers the same JSON whatever the request carries (a query naming another backend,
  `Host`, `X-Forwarded-Host`, a cookie), with `Cache-Control: no-store`. The gate renders nothing of its children until
  the values arrive, so no sign-in redirect starts before them. No source reads `NEXT_PUBLIC_`.
- **Built server:** a script run by `web-check` after `npm run build` starts each standalone `server.js` twice with
  different environments and reads two different `/api/config` answers (nothing frozen at build), then starts it with
  a malformed URL and expects exit 1 with the variable named.
- **Chart:** goldens regenerated; invariants that the UI's variables follow the hosts and the operators' issuer (the
  same string as the backend's `AISOLATE_ISSUER_URI`, with and without an operators' provider of its own), that the
  chat URL appears only with the chat or `chatUrl`, that `…_ALLOW_HTTP` appears only on an `http://` release, and that
  the UI and chat images default to the public registry.
- **On a cluster:** `scripts/local-cluster.sh` does not exist in either repository. The check runs on a kind cluster,
  as the earlier cluster checks did: the chart from its branch with `headless: false`, `platform.chat.enabled`, its own
  Keycloak and only hosts set, the two images built from this branch and loaded into kind, no image built for the
  hosts. It checks that the UI's sign-in lands on the operators' realm and that a built version's **Try it** opens the
  chat at that version.

## 11. For review

1. §3.9 reverses the handoff's order (product first): the chart's merge request merges first, for §8's reason.
2. §3.8: the chart pins the UI and the chat by tag, as it pins the seven, not by digest.
3. §3.3: every bad value stops the pod, the optional ones included, rather than being dropped with a log line.
4. §7: no compatibility period for building the old way; an old-built image keeps working under the new chart.
