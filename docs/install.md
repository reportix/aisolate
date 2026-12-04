# Install AIsolate

AIsolate runs in a namespace of the organisation's Kubernetes cluster, from one Helm chart (the chart in
[`aisolate-chart`](https://github.com/reportix/aisolate-chart)). What the cluster, the identity provider, the
databases and the model server must provide comes first.

## Cluster requirements

- Kubernetes 1.29 or newer, with a CNI that enforces NetworkPolicy (Calico, Cilium). A CNI without policy
  support enforces nothing and says nothing.
- The namespace `aisolate`, labelled `pod-security.kubernetes.io/enforce=restricted`. Every pod runs under the
  restricted Pod Security Standard.
- An ingress controller for the release host. A chat stream sends nothing while the model thinks, up to 90 s:
  every proxy and load balancer in front of it needs an idle timeout above that (an AWS ALB's default is 60 s).
- Optional: a runtime class (gVisor, Kata) for every pod the controller renders, airlock, MCP server and
  discovery, `platform.airlock.runtimeClassName`.
- Optional: on a cluster whose node pools are tainted, `platform.scheduling.nodeSelector` and
  `platform.scheduling.tolerations` go on those same pods, besides the chart's own; the chart passes them to the
  controller as its settings' `scheduling.nodeSelector` and `scheduling.tolerations`.

## Identity provider requirements

AIsolate ships no identity provider. Two groups of people sign in, and they may come from two providers: the
**operators** (AIsolate's own users: admins, auditors, developers) sign in to the AIsolate UI and the CLI, and the
**application users** (who ask airlocks through a chat or any client) sign in to the application's chat. The chart's `platform.identity` is the application users' provider, which the airlock and MCP pods trust, and the backend for a conversation's open;
`platform.identity.operators` is the operators' one, which the backend trusts and the UI and the CLI sign in at. Leave it empty and one provider serves both.
A space and an airlock list the roles they admit, and the provider must put the organisation's roles in the token's roles claim: a space's roles may ask every airlock of the space, an airlock's own roles that airlock only
([Roles](concepts.md#vocabulary)). Any OpenID Connect provider authenticates the people (Keycloak, Microsoft Entra ID, Okta).

| Requirement | Provider | Detail |
|---|---|---|
| OIDC discovery and JWKS | both | AIsolate validates tokens with the published keys and calls the provider for nothing else. |
| The audience `aisolate` | both | Every token AIsolate accepts carries `aud: aisolate`. In Keycloak: an audience mapper that every client gets as a realm default, registered ones too. |
| `email` | both | Every token carries it, and the provider issues only verified addresses: an application user's feeds the row filters and the audit line, and the identity join matches it to the organisation's records; an operator's is how a space names its developers. AIsolate does not check `email_verified`. |
| A roles claim | both | `realm_access.roles` by default; the chart's `platform.identity.rolesClaim` names another dot path (`roles` for Microsoft Entra ID app roles, `groups` for Okta), which the airlock pods and the MCP servers then read as `AISOLATE_ROLES_CLAIM`, and the backend too unless `platform.identity.operators.rolesClaim` names the operators' own. `aisolate-admin` opens the AIsolate UI and CLI, `aisolate-auditor` reads the audit trail alone, and neither asks an airlock. |
| `auth_time` | operators' | Every access token carries it (Keycloak: the client scope `basic`, a realm default), so a reveal of a stored credential can tell a login from five minutes ago from one from last week. Without it a reveal is refused, `the identity provider sends no auth_time claim`, and nothing else changes. A direct grant carries none even then: only a browser login does. |
| Public PKCE clients | operators' | `aisolate-ui` for the AIsolate UI; `aisolate-cli` with the redirect `http://127.0.0.1/*`; the CLI asks for `openid profile email` and its session lasts as long as the provider's sign-in session. |
| The chat's client | application users' | Dynamic client registration (RFC 7591) with the chat's host trusted, or a registered public PKCE client. An airlock admits it by its client id in `access.callers`, or with `*`. |

A role every token carries (Keycloak's `default-roles-<realm>`, `offline_access`) admits everyone who holds a token: never list one in `access.roles`.

The demo has two realms on one Keycloak: `aisolate` (`docker/keycloak/realm-aisolate.json`) for the operators, with the clients `aisolate-ui` and `aisolate-cli`, and `acme` (`docker/keycloak/realm-acme.json`) for the application users, with the chat's clients. Both are complete examples.

Two providers on one host share the egress peer `platform.identity.egress`. A separate operators' host needs its own `platform.identity.operators.egress`, or the backend cannot reach it. The backend also reaches the users' identity provider, at the peer `platform.identity.egress` names as the pods do, to check a person's token when a pod opens their conversation (`AISOLATE_USERS_ISSUER_URI`, [Configuration](configuration.md#backend)); the backend's rule for HTTPS to a public address is rendered, once for both providers, whenever either provider has no egress peer. The release host's `/.well-known/oauth-protected-resource` always names the application users' issuer; the backend host's names the operators'.

## Database roles

Each data source connects as its own role, with `statement_timeout` set on the role:

| The role of a data source read by | Role grants |
|---|---|
| A tool plugin alone | SELECT on the entities' tables, with `default_transaction_read_only` set on the role. |
| A context preparator too | SELECT on the entities' tables and the documents, UPDATE of the embedding column only; no read-only default, which would refuse that UPDATE. |

## Model server

Ollama, reachable from the airlock pods at the LLM URL each airlock resolves, from itself or its
space. The templates set no provider, URL or model: set them on the space or the airlock. Their
comments name `granite4.1:8b` and `nomic-embed-text`; a model nobody sets is the airlock pod's default. Ollama
has no authentication: run it where it has no egress of its own.

### Amazon Bedrock

A model can be on Amazon Bedrock instead (`provider: bedrock`; [Amazon Bedrock](bedrock.md)). It needs:

- **An IAM user** whose policy allows `bedrock:InvokeModel` on the named inference profiles
  (`arn:aws:bedrock:<region>:<account>:inference-profile/<id>`) and on their models in every Region a profile routes
  to (`arn:aws:bedrock:*::foundation-model/<model>`), and nothing else. Its access key id and secret are typed on the
  model's form in the AIsolate UI. They are long-lived: rotate them ([the
  policy](bedrock.md#the-keys-and-the-iam-policy)).
- **Egress to the endpoint's host**, `bedrock-runtime.<region>.amazonaws.com` or a private endpoint's, mapped in
  `platform.egress.hosts` or listed in `platform.egress.proxy.domains`. The Java pods reach it through the proxy by
  the JDK's proxy options and the Python pods by `HTTPS_PROXY` ([The egress](bedrock.md#the-egress)).
- **The account's access** to each model, in the Region of the URL: a Region not enabled for the account looks like
  refused credentials ([Errors](bedrock.md#errors)).
- **Optionally `platform.llms.bedrock.crossRegion`**: `any` (the default), `geography` (model ids and geography
  profiles) or `none` (model ids alone), to hold back the profiles that route a request to other Regions. A
  version that sees a Bedrock model the setting does not admit is `Invalid` ([Where Bedrock processes a
  request](bedrock.md#where-bedrock-processes-a-request)).

## Install the chart

```bash
kubectl create namespace aisolate
kubectl label namespace aisolate pod-security.kubernetes.io/enforce=restricted
helm repo add aisolate https://sonatype.reportix.com/repository/helm-public
helm install aisolate aisolate/aisolate --namespace aisolate --values values.yaml
```

The chart pins the AIsolate images of its release by digest, all but the AIsolate UI's and the chat's: they
carry their deployment's URLs from the build, so with `headless: false` build `apps/frontend/Dockerfile` and name
the image by digest under `platform.frontend.image` (the chat's, from `apps/chat/Dockerfile`, under
`platform.chat.image`). The values file carries `headless` (the default `true` installs no AIsolate UI; `false` adds
the UI, its backend and the backend's database), the identity provider under `platform.identity`, and under
`platform.egress` the cluster's DNS and ingress peers and the hosts of the LLM and of every data source a space or
an airlock names. The steps and every parameter are in the
[chart README](https://github.com/reportix/aisolate-chart/blob/main/chart/README.md).

The backend's database keeps the spaces, the airlocks, the audit trail, the key directory and the conversations on the
PersistentVolumeClaim `db`
(`persistence.postgres.storage.size`, default `8Gi`; `.storageClass`, empty for the cluster's default), so it
outlives its pod; `helm uninstall` deletes it. The audit is only as durable as that database: back it up.
The keys of the key directory open only under the master key in the Secret `audit-key`, or in the Secret
`platform.audit.keys.existingSecret` names ([Person keys](security.md#person-keys)): back that Secret up as well, and
keep its backup apart from the database's, since whoever holds both opens every key. A render without cluster access
(Argo CD, `helm template`) cannot keep the generated `audit-key` and makes a new master key each time: name a Secret
in `platform.audit.keys.existingSecret` before this version, the first to make person keys, runs. Otherwise every
line sealed for a person whose key an earlier master key wrapped is sealed under a key the present one does not open;
the backend logs an ERROR at start when it holds such keys. Lose the master key, or render a new one as above, and
every conversation is gone for good: each person's memory key is replaced at their next conversation
([Security, Conversations](security.md#conversations)).

An airlock whose `Airlock` sets `spec.conversations.keep` has each person's questions kept there, sealed under their
memory key ([Conversations](security.md#conversations)). The chart's `platform.conversations.retentionDays` (30),
`.maxRetentionDays` (90), `.maxExchanges` (200) and `.maxPerPerson` (500), each a whole number from 1 to 2147483647
or the chart refuses it, are the install's bounds: the days a conversation may sit idle before it is removed for an
airlock that names none, the most days any airlock's retention may be, the exchanges a conversation keeps and the
conversations a person keeps in one airlock ([Configuration](configuration.md#backend)). A removed conversation can
survive, sealed, in a database backup, beside its wrapped key; how long backups live is the operator's decision.

The same database keeps every airlock's code, the artifact a deploy brings (a jar, or a Python zip with its
dependencies), which each pod fetches from the backend at start. No size limit applies by default: the API host's
Ingress takes a body of any size, and `platform.backend.maxArtifactSize` (for example `500MB`) makes the backend
refuse a larger artifact before storing it. Size the PersistentVolumeClaim for the artifacts too.

### Upgrade

Helm installs the definitions in the chart's `crds/` on the first install only, and never changes them on an
upgrade. Apply them yourself, with `kubectl`, before the upgrade that brings conversations: until the `Airlock`
definition lists `spec.conversations`, no airlock keeps anything. That upgrade, with the AIsolate UI, also gives the controller the
backend's conversation URL (`conversations.url`), which changes the pod template of every version's airlock
Deployment, so every version's airlock pod restarts once. The Deployment's strategy is `Recreate`: the old pod stops
before the new one starts, and the airlock answers nothing meanwhile ([The pods of an
airlock](configuration.md#the-pods-of-an-airlock)).

## Verify

```bash
kubectl -n aisolate get spaces,airlocks
helm test aisolate --namespace aisolate
```

`helm test` proves from inside the cluster that an airlock pod and an MCP server are unreachable except through
the ingress.
