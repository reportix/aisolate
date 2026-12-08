# AIsolate UI

Where the admin defines a **space** (its developers and roles, its models and its data sources) and its developers its **airlocks** (the
roles that may ask them, and their own models and data sources over the space's), start a **version** of
an airlock by name and read each version's code, which `aisolate deploy` brings, as a graph, in details and
as tools. A value an
airlock does not set reads "from the space" or "from the platform". What each page holds and what a save does:
[Define airlocks in the AIsolate UI](../../docs/develop.md#define-airlocks-in-the-aisolate-ui).

```bash
npm ci                        # from the repository root, installs the whole web workspace
npm run dev -w apps/frontend  # http://localhost:3001
```

Environment (`apps/frontend/.env.local`, read by the server when it starts; `.env.example` lists them):
`AISOLATE_UI_BACKEND_URL`, `AISOLATE_UI_OIDC_AUTHORITY` and `AISOLATE_UI_OIDC_CLIENT_ID` (default `aisolate-ui`), optionally
`AISOLATE_UI_TRACE_URL`, `AISOLATE_UI_CHAT_URL`, and for the Help menu's Documentation and Source links `AISOLATE_UI_DOCS_URL`
(default the docs on aisolate.ai) and `AISOLATE_UI_SOURCE_URL` (AGPL-3.0 section 13; default the GitHub repository).
`AISOLATE_UI_ALLOW_HTTP=true` admits the compose stack's `http://localhost` hosts. Every variable, its rule and the
chart value that sets it: [Configuration](../../docs/configuration.md#clients). Sign-in is
AIsolate's own identity provider (the operators': locally the realm `aisolate`, not the organisation's `acme`, whose
users ask the airlocks); the realm role `aisolate-admin` may do everything, and each space names its
developers (its airlocks) and roles (who only ask), which the space's `caller_role` tells the pages.
Demo operators: `jasmine` (a developer once an admin lists her e-mail as a developer of a space), `andrew` and `nora` (admins),
`auditor` (reads the audit), `guest` (no role), password `password`.

Shared look and helpers come from `../../libs/ui` (`@aisolate/ui`): the design tokens are in its `theme.css`. The words
the UI keeps to: Roles and Developers (never Members or Users), Models (never LLMs), Data sources, Versions
(a version, never an AirlockVersion), Overview, Graph, Details, Tools. Gates, from the repository root: `npm run lint && npm run format && npm test && npm run build`.
The image builds from the repository root: `docker build -f apps/frontend/Dockerfile .`, with no build argument.
