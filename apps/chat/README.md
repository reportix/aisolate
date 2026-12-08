# AIsolate chat

An AIsolate chat client (how a client connects: [Connect a client](../../docs/api.md#connect-a-client)).
Connected with one button: the chat discovers the company identity provider from AIsolate (`/.well-known/oauth-protected-resource`), registers itself once (RFC 7591, forwarded
through `/api/aisolate/register` because browsers may not register anonymously), and sends the user to
the identity provider's login (PKCE). No username, password or API key is ever entered in the chat.

```bash
npm ci                    # from the repository root, installs the whole web workspace
npm run dev -w apps/chat  # http://localhost:3000
```

Environment (`apps/chat/.env.local`, read by the server when it starts; `.env.example` lists them):
`AISOLATE_CHAT_RELEASE_URL` (the release host) and optionally `AISOLATE_CHAT_AIRLOCK_ID` (an airlock to preselect);
`AISOLATE_CHAT_ALLOW_HTTP=true` admits an `http://` host. Every variable and rule:
[Configuration](../../docs/configuration.md#clients). The composer's picker offers every airlock
AIsolate admits for the signed-in user, and a second pill its versions once there are several (its newest
unless another is picked); the sidebar lists the chats, newest first, and a chat stays bound to the
airlock it was started in. Where a chat lives depends on its airlock. An airlock that keeps conversations (its
listing's `conversations`) holds its chats: the sidebar reads the person's conversations from it, a page at a time
with a "More" row for the next, opening one reads its exchanges back, and deleting one deletes it at the airlock. A
new chat of such an airlock names its id in every request and is held in memory only: no question, answer or title
of it is written to the browser, and signing out leaves its conversations at the airlock. The chats of any other
airlock, and those of an install that keeps no conversation (the list answers 404), are kept in the browser as
before. The last airlock and version, the open chat's id, each user's own browser-kept chats (dropped on sign-out)
and the registration live in the browser's localStorage; the registration keeps its RFC 7592 management
token, which can read or drop only this browser's client. Access tokens stay in memory.

`src/ui/` holds the chat's look: a neutral gray sidebar, answers on white, purple for what is selected and for
source markers, 12–16px radii and soft shadows, Geist from the `geist` package (design tokens in `theme.css`, every
text/background pair checked for WCAG AA by a test; Banner, Button, UserMenu, Avatar). The HTTP and OIDC helpers
come from `../../libs/ui` (`@aisolate/ui`), shared with the AIsolate UI.
Gates, from the root: `npm run lint && npm run format && npm test && npm run build`. The image builds from the
repository root: `docker build -f apps/chat/Dockerfile .`, with no build argument.
