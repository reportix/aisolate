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
**application users** (who ask airlocks through a chat or any client) sign in to the application's chat. The chart's `platform.identity` is the application users' provider, which the airlock and MCP pods trust, and the backend for a conversation's open and a person's history requests;
`platform.identity.operators` is the operators' one, which the backend trusts and the UI and the CLI sign in at. Leave it empty and one provider serves both.
A space and an airlock list the roles they admit, and the provider must put the organisation's roles in the token's roles claim: a space's roles may ask every airlock of the space, an airlock's own roles that airlock only
([Roles](concepts.md#vocabulary)). Any OpenID Connect provider authenticates the people (Keycloak, Microsoft Entra ID, Okta).

| Requirement | Provider | Detail |
|---|---|---|
| OIDC discovery and JWKS | both | AIsolate validates tokens with the published keys and calls the provider for nothing else. |
| The audience `aisolate` | both | Every token AIsolate accepts carries `aud: aisolate`. In Keycloak: an audience mapper that every client gets as a realm default, registered ones too. |
| `email` | both | Every token carries it, and the provider issues only verified addresses: an application user's feeds the row filters and the audit line, and the identity join matches it to the organisation's records; an operator's is how a space names its developers and its builders, and the e-mail of a person who asks an airlock is how a draft names its testers. With two providers a builder, named by the e-mail of their operators' sign-in, needs an account at the provider of the people who ask airlocks with the same e-mail, and a role the airlock lists, to try their own draft. AIsolate does not check `email_verified`. |
| A roles claim | both | `realm_access.roles` by default; the chart's `platform.identity.rolesClaim` names another dot path (`roles` for Microsoft Entra ID app roles, `groups` for Okta), which the airlock pods and the MCP servers then read as `AISOLATE_ROLES_CLAIM`, and the backend too unless `platform.identity.operators.rolesClaim` names the operators' own. `aisolate-admin` opens the AIsolate UI and CLI, `aisolate-auditor` reads the audit trail and requests to read a person's audit text, `aisolate-audit-approver` decides those requests and reads no audit line, and none of them asks an airlock. |
| `sub` | operators' | Every access token carries it (Keycloak: the client scope `basic`, a realm default). An opening is its requester's by it, and an approver is told from the requester by it: a token without it, or with a blank one, is refused 403 `forbidden` on a request for an opening, on each of its steps, on the lists of the caller's openings and of those waiting for them, and on a read within an opening ([API](api.md#the-openings-endpoints)). |
| `auth_time` | operators' | Every access token carries it (Keycloak: the client scope `basic`, a realm default), so a reveal of a stored credential can tell a login from five minutes ago from one from last week. Without it a reveal is refused, `the identity provider sends no auth_time claim`, and nothing else changes. A direct grant carries none even then: only a browser login does. |
| Public PKCE clients | operators' | `aisolate-ui` for the AIsolate UI; `aisolate-cli` with the redirect `http://127.0.0.1/*`; the CLI asks for `openid profile email` and its session lasts as long as the provider's sign-in session. |
| The chat's client | application users' | Dynamic client registration (RFC 7591) with the chat's host trusted, or a registered public PKCE client. An airlock admits it by its client id in `access.callers`, or with `*`. |

**The approver's role.** Create the realm role `aisolate-audit-approver` in the organisation's identity provider, beside
`aisolate-admin` and `aisolate-auditor`, and give it to the people who decide a request to read a person's audit text
([Audit, Openings](audit.md#openings)). A request needs one approver, never its requester, so by default two people
take part: an auditor and a different person with this role. An install that has one person for both sets
`platform.audit.openings.approvals` to `1`, and then every request is approved as it is made and the record says so;
the other settings are in [Configuration](configuration.md). On the chart's own Keycloak, an operators' realm that was
imported before this role existed does not gain it: create it in the admin console.

A role every token carries (Keycloak's `default-roles-<realm>`, `offline_access`) admits everyone who holds a token: never list one in `access.roles`.

The demo has two realms on one Keycloak: `aisolate` (`docker/keycloak/realm-aisolate.json`) for the operators, with the clients `aisolate-ui` and `aisolate-cli`, and `acme` (`docker/keycloak/realm-acme.json`) for the people who ask the airlocks, with the chat's clients and the machine client `reporting` (client credentials, a token without an e-mail), which a gateway's `onBehalfOf` may list so that it names the person it asks for ([API](api.md#the-gateway-endpoints)). Both are complete examples. The chart's demo cast (`platform.keycloak.demoUsers`) creates `reporting` in the users realm too, its secret the install's Keycloak Secret's `reporting-secret`; no gateway lists it until its `onBehalfOf` names it. Its demo users include `auditor`, `approver` (the approver's role alone) and `auditor-approver` (both roles, which approves other people's requests only).

Two providers on one host share the egress peer `platform.identity.egress`. A separate operators' host needs its own `platform.identity.operators.egress`, or the backend cannot reach it. The backend also reaches the users' identity provider, at the peer `platform.identity.egress` names as the pods do, to check a person's token when a pod opens their conversation or asks for their history (`AISOLATE_USERS_ISSUER_URI`, [Configuration](configuration.md#backend)); the backend's rule for HTTPS to a public address is rendered, once for both providers, whenever either provider has no egress peer. The release host's `/.well-known/oauth-protected-resource` always names the application users' issuer; the backend host's names the operators'.

## A connector's identity provider

A connector ([Connectors](connectors.md)) exchanges the token of the person asking, at the identity provider of the
people who ask airlocks, for one meant for its tool server. Until a connector is made AIsolate holds no credential
there; this section is what the identity provider's admin sets, once, in the realm of the people who ask airlocks (the
chart's `platform.identity`, not the operators' realm). The exchange is the standard one, RFC 8693.

| What the admin sets | In Keycloak's console | Why |
|---|---|---|
| A confidential client, with a secret, whose id is the tool server's `clientId` (`aisolate` when the airlock's tool server names none) | Clients, Create client: Client authentication on, and no flow ticked (standard flow, direct access grants, implicit flow and service accounts off) | AIsolate authenticates the exchange with it |
| That client may exchange tokens | Its Capability config: **Standard token exchange** on | An exchange is refused for a client without it |
| People's tokens name that client in their audience | Nothing to do for `aisolate`: every token AIsolate accepts already has `aud: aisolate` (above). A client of another id needs an audience mapper in the scope people's tokens get | An identity provider exchanges a token only for a client the token is meant for |
| The client may ask for the tool server's audience | The tool server as a client of its own, and a client scope with an **Audience** mapper that adds it (included client audience), among the exchange client's default client scopes | The exchanged token is meant for that server alone |

As commands, against Keycloak's admin tool, with the realm `acme`, the exchange client `aisolate` and the tool server
`archive-api`:

```bash
kcadm.sh config credentials --server https://idp.example.org --realm master --user admin

# 1 and 2: the confidential client that may exchange, every flow off
CLIENT=$(kcadm.sh create clients -r acme -i \
  -s clientId=aisolate -s publicClient=false -s clientAuthenticatorType=client-secret \
  -s standardFlowEnabled=false -s implicitFlowEnabled=false \
  -s directAccessGrantsEnabled=false -s serviceAccountsEnabled=false \
  -s 'attributes."standard.token.exchange.enabled"=true')

# its secret: the admin or a developer of the space types it on the airlock's Tool servers tab, where the tool
# server's Secret is made
kcadm.sh get clients/$CLIENT/client-secret -r acme --fields value

# 4: the tool server as a client of its own, and a scope that puts its audience in a token
kcadm.sh create clients -r acme -s clientId=archive-api -s publicClient=false \
  -s standardFlowEnabled=false -s implicitFlowEnabled=false \
  -s directAccessGrantsEnabled=false -s serviceAccountsEnabled=false
SCOPE=$(kcadm.sh create client-scopes -r acme -i -s name=archive-api -s protocol=openid-connect \
  -s 'attributes."include.in.token.scope"=false')
kcadm.sh create client-scopes/$SCOPE/protocol-mappers/models -r acme \
  -s name=archive-api-audience -s protocol=openid-connect -s protocolMapper=oidc-audience-mapper \
  -s 'config."included.client.audience"=archive-api' -s 'config."access.token.claim"=true' \
  -s 'config."id.token.claim"=false'

# the scope is a default scope of the exchange client alone
kcadm.sh update clients/$CLIENT/default-client-scopes/$SCOPE -r acme -n
```

**Where the secret is typed.** The client's secret is typed once, by the admin or a developer of the space, whoever may
save the airlock, on the airlock's **Tool servers** tab in the AIsolate UI (Add, or Edit to replace it), or sent as
`client_secret` through the API ([Documents](documents.md#an-airlocks-tool-servers-in-the-aisolate-ui-and-the-api)).
The backend keeps it as a Secret in the release's namespace, and only an admin can read it back, with View on that tab,
signed in within the last five minutes. The identity provider's admin hands the secret to whoever types it. When the
secret is changed at the identity provider, every call fails with `exchange_refused` until the new secret is typed on
the Tool servers tab. Nothing of it is a value of the chart.

The tool server's audience is the airlock's `audience` for that server, and the client scope's audience must be the same
text. Keep the scope out of the realm's default scopes: a person's token for the chat should not name the tool server.

**Why the connector always sends an audience.** A client made in the console gets the realm's default client scopes,
which may include AIsolate's own audience scope. An exchange without `audience` would then answer a token that names
`aisolate` as well as the tool server, which an airlock would take, and a tool server holding it could ask an airlock as
the person. So the connector always asks for the tool server's audience alone, and fails the request
(`exchange_refused`) when the token that comes back does not name it or names an audience the pod accepts.

**One client or one each.** One client may serve every connector, or each tool server's `clientId` may name a client of
its own, which keeps the secrets apart; a client per connector must then be in the audience of people's tokens, by a
mapper like the one above in the scope people's tokens carry.

**The token endpoint.** The connector's pod finds the endpoint from the issuer's discovery document, at its first
exchange. With the chart's Keycloak the pods reach Keycloak through its Service, while its discovery document names its
public address, which the connector's NetworkPolicy does not admit. So the chart (0.2.32 and later) sets
`platform.identity.tokenUri` for you when the chart's Keycloak serves the users and `platform.identity.issuerUri` is
empty: the users realm's token endpoint on Keycloak's Service, `http://keycloak.<namespace>.svc:8080/realms/<users
realm>/protocol/openid-connect/token`, as `jwkSetUri` does for the keys. Set it yourself for an identity provider the
pods reach at another address; leave it empty to use the discovery document. The controller gives it to a connector's
pod alone as `AISOLATE_CONNECTOR_TOKEN_URI` ([Configuration](configuration.md#a-connector-pod)), and its host counts
with the issuer's and the keys' when the install decides what goes through the egress proxy.

**The tool server's host** must be mapped in `platform.egress.hosts` (or proxied), as a model's or a data source's is;
a connector whose host is neither is `Invalid` and runs nothing ([Documents](documents.md#an-airlocks-tool-servers)).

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

The chart pins every AIsolate image of its release by tag, the AIsolate UI's and the chat's included, so there is
nothing to build; `digest` stays your choice and wins. The values file carries `headless` (the default `true` installs no AIsolate UI; `false` adds
the UI, its backend and the backend's database), the identity provider under `platform.identity`, and under
`platform.egress` the cluster's DNS and ingress peers and the hosts of the LLM and of every data source a space or
an airlock names. The steps and every parameter are in the
[chart README](https://github.com/reportix/aisolate-chart/blob/main/chart/README.md).

The backend's database keeps the spaces, the airlocks, the audit trail, the key directory and the conversations on the
PersistentVolumeClaim `db`
(`persistence.postgres.storage.size`, default `8Gi`; `.storageClass`, empty for the cluster's default), so it
outlives its pod; `helm uninstall` deletes it. The audit is only as durable as that database: back it up.
With the `secret` provider, the keys of the key directory open only under the master key in the Secret
`audit-key`, or in the Secret
`platform.audit.keys.existingSecret` names ([Person keys](security.md#person-keys)): back that Secret up as well, and
keep its backup apart from the database's, since whoever holds both opens every key. A render without cluster access
(Argo CD, `helm template`) cannot keep the generated `audit-key` and makes a new master key each time: name a Secret
in `platform.audit.keys.existingSecret` before this version, the first to make person keys, runs. Otherwise every
line sealed for a person whose key an earlier master key wrapped is sealed under a key the present one does not open;
the backend logs an ERROR at start when it holds such keys. Lose the master key, or render a new one as above, and
every conversation is gone for good: each person's memory key is replaced at their next question, never by reading
their history, which until then shows those conversations unreadable
([Security, Conversations](security.md#conversations)).

An airlock whose `Airlock` sets `spec.conversations.keep` has each person's questions kept there, sealed under their
memory key ([Conversations](security.md#conversations)), and each answer kept beside its question, for the person to read
back. The chart's `platform.conversations.retentionDays` (30),
`.maxRetentionDays` (90), `.maxExchanges` (200) and `.maxPerPerson` (500), each a whole number from 1 to 2147483647,
and `.maxAnswerBytes` (262144), a whole number from 1 to 16777216, or the chart refuses it, are the install's bounds: the days a conversation may sit idle before it is removed for an
airlock that names none, the most days any airlock's retention may be, the exchanges a conversation keeps, the
conversations a person keeps in one airlock and the largest answer document kept, in bytes ([Configuration](configuration.md#backend)). A removed conversation can
survive, sealed, in a database backup, beside its wrapped key, its answers sealed as its questions are; how long backups live is the operator's decision.

The same database keeps every airlock's code, the artifact a deploy brings (a jar, or a Python zip with its
dependencies), which each pod fetches from the backend at start. No size limit applies by default: the API host's
Ingress takes a body of any size, and `platform.backend.maxArtifactSize` (for example `500MB`) makes the backend
refuse a larger artifact before storing it. Size the PersistentVolumeClaim for the artifacts too.

### The master key in AWS KMS

`platform.audit.keys.provider: aws-kms` keeps the master key in a KMS key of the customer's, and has KMS wrap and open
every person's keys ([Person keys](security.md#person-keys)); no `audit-key` Secret is rendered then. The key, made
for AIsolate alone, is a symmetric encryption key (`SYMMETRIC_DEFAULT`, usage `ENCRYPT_DECRYPT`) in KMS's own key
store, not a CloudHSM or an external one, named by its key ARN in `platform.audit.keys.awsKms.keyId`:
`arn:aws:kms:eu-west-2:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab`. An alias or a bare key id stops the
backend at start. Use a single-Region key: a multi-Region key's replicas each carry a key policy of their own, and
each opens the same wrapped keys. Set `.region` only to state the ARN's Region, and `.endpoint` only for an emulator
([Configuration](configuration.md#backend)).

Automatic key rotation can stay on: the ARN does not change. A different key never replaces it on an install: the keys
wrapped under the former one do not open under the new one. As with a new master key, the backend logs an ERROR at
start, and replaces each person's memory key at their next question, their earlier conversations lost with it;
reading their history replaces none, and shows those conversations unreadable
([Security, Conversations](security.md#conversations)).

Choose the provider at the first install: changing it later, from `secret` to `aws-kms` or back, is not supported,
since neither opens a key the other wrapped. Each person's memory key is replaced at their next question, every
conversation lost with it (reading their history replaces none), and a person who already had an audit key keeps it, so every line sealed for them, after
the change as well, stays sealed under a key the new provider does not open; changing back does the same to the keys
made in between.

- **Credentials**, the backend's AWS role, through the AWS SDK's default chain: IAM roles for service accounts
  (`platform.audit.keys.awsKms.serviceAccountAnnotations: {eks.amazonaws.com/role-arn: <role ARN>}`); or EKS Pod
  Identity (an association for the ServiceAccount `backend`, and
  `platform.audit.keys.awsKms.credentialsEgress: {cidr: 169.254.170.23/32, port: 80}`); or, as a last resort, static
  keys in a Secret (`platform.audit.keys.awsKms.credentialsSecret`), which are long-lived. Static keys are an IAM
  user's, not a role's: the user's ARN (`arn:aws:iam::<account>:user/<name>`) then takes the place of
  `role/aisolate-backend` in the key policy's AIsolate statements and as the grant's grantee (`kms:GranteePrincipal`,
  `--grantee-principal`). The role, or that user, needs no IAM policy for this key: the key policy below grants it
  what it needs, and without the account's default statement no IAM policy can allow anything on the key (one that
  denies still applies). With that statement, an IAM policy that allowed `kms:Decrypt` on the key would get around
  the split by purpose.
- **Egress**: empty, `platform.audit.keys.awsKms.egress` is HTTPS to a public address, which also reaches STS's public
  endpoint for IAM roles for service accounts. That rule excepts private addresses, so it reaches no VPC endpoint:
  with KMS's, name its subnets as the peer (`cidr`, `port: 443`); with STS's, name its subnets in `credentialsEgress`
  (`cidr`, `port: 443`), whether KMS has a peer or not. With a KMS peer the chart renders no public rule for KMS, so
  STS then needs a way of its own: its VPC endpoint in `credentialsEgress`, unless the backend's rule for HTTPS to a
  public address, rendered whenever an identity provider has no egress peer, already reaches STS's public endpoint.
  `.endpoint` stays empty, since with private DNS the Region's name resolves to the VPC endpoint.
- **Quotas**: a new person costs one `GenerateDataKeyPairWithoutPlaintext` (RSA_3072), limited by default to 4 a
  second per account and Region (0.5 in the China Regions) and shared with the account's other callers. Beyond that,
  a new person's first exchange is refused with 503 `audit unavailable` until KMS admits the call (with
  `platform.audit.failClosed` off, answered and its line dropped). Raise the quota in Service Quotas before many
  people start at once. A person's first conversation costs one `GenerateDataKeyWithoutPlaintext` (AES_256), and
  their conversations one `Decrypt` per five minutes of activity, the time the backend keeps a memory key unwrapped.
  These two share the symmetric quota of 10,000 a second or more; a conversation whose call KMS refuses is answered
  without its earlier questions, and its exchange is not kept ([Conversations](security.md#conversations)). A memory
  key that no longer opens is not kept unwrapped, so while it stays so each list or read of that person's
  history with a text to open logs one WARN and costs at most one `Decrypt` (none when the key is another KMS key's),
  until their next question replaces the key.
- **Deletion**: scheduling the key's deletion (a waiting period of 7 to 30 days) at once stops new persons (503);
  once a person's memory key has left the backend's memory (five minutes at most), their exchanges are answered
  without their conversation and not kept; openings will wait for the key service. Cancel it within the period, then
  enable the key, which a cancelled deletion leaves disabled. A deleted key takes every sealed audit text and every
  conversation with it.
- **The key policy**, by purpose, as below, on a key made for AIsolate alone: its policy is exactly these statements
  (with the approvers' statements further down in place of `AIsolateOpensAuditKeys`, when KMS is to enforce two-person
  approval), the customer's own administrators' role in place of `kms-key-administrators`, and nothing else. A key
  made with a default policy holds more, each statement a way around the split by purpose and the approvers' grants:
  the account's default statement (`arn:aws:iam::<account>:root` with `kms:*`), which lets any IAM policy of the
  account, `AdministratorAccess` among them, allow anything on the key; and, when the console wrote the policy, "Allow
  use of the key", whose key users may `kms:Decrypt` and `kms:ReEncrypt*`; the key administrators' `kms:Create*`,
  which covers `kms:CreateGrant`; and "Allow attachment of persistent resources", with `kms:CreateGrant` too. A grant
  already on the key does the same. Re-encrypting is as good as decrypting: `kms:ReEncryptFrom`, given a wrapped key
  from the database and its person's subject, wraps an audit key again under a KMS key the caller holds, which then
  opens it. So check that no statement but the AIsolate statements and, when KMS is to enforce two-person approval,
  the approvers' allows `kms:Decrypt`, `kms:ReEncrypt*`, `kms:CreateGrant` or a wildcard that covers one of them
  (such as `*`, `kms:*`, `kms:Create*` or `kms:Re*`), that the administrators' statement holds no cryptographic
  operation and no `kms:CreateGrant`, and that `aws kms list-grants` on the key shows no grant but those the approvers
  issue. An administrator can still change the policy, and KMS logs that too.

KMS checks a new key policy against whoever applies it, and refuses one that would leave them unable to change it
again: apply this one as the administrators' role it names. Without the account's statement, that role alone changes
the policy: keep it, since a key whose administrators' role is lost is left to AWS Support.

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "KeyAdministrators",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/kms-key-administrators" },
      "Action": [
        "kms:DescribeKey", "kms:GetKeyPolicy", "kms:PutKeyPolicy", "kms:GetKeyRotationStatus",
        "kms:EnableKeyRotation", "kms:ListGrants", "kms:ListResourceTags", "kms:TagResource",
        "kms:UntagResource", "kms:EnableKey", "kms:DisableKey", "kms:ScheduleKeyDeletion", "kms:CancelKeyDeletion"
      ],
      "Resource": "*"
    },
    {
      "Sid": "AIsolateMakesAuditKeys",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-backend" },
      "Action": "kms:GenerateDataKeyPairWithoutPlaintext",
      "Resource": "*",
      "Condition": {
        "StringEquals": { "kms:EncryptionContext:aisolate:purpose": "audit-text", "kms:DataKeyPairSpec": "RSA_3072" },
        "ForAllValues:StringEquals": { "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"] },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    },
    {
      "Sid": "AIsolateMakesMemoryKeys",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-backend" },
      "Action": "kms:GenerateDataKeyWithoutPlaintext",
      "Resource": "*",
      "Condition": {
        "StringEquals": { "kms:EncryptionContext:aisolate:purpose": "memory" },
        "ForAllValues:StringEquals": { "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"] },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    },
    {
      "Sid": "AIsolateOpensMemoryKeys",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-backend" },
      "Action": "kms:Decrypt",
      "Resource": "*",
      "Condition": {
        "StringEquals": { "kms:EncryptionContext:aisolate:purpose": "memory" },
        "ForAllValues:StringEquals": { "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"] },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    },
    {
      "Sid": "AIsolateOpensAuditKeys",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-backend" },
      "Action": "kms:Decrypt",
      "Resource": "*",
      "Condition": {
        "StringEquals": { "kms:EncryptionContext:aisolate:purpose": "audit-text" },
        "ForAllValues:StringEquals": { "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"] },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    }
  ]
}
```

AIsolate opens a person's audit key only to read that person's lines within an opening
([Audit, Openings](audit.md#openings)): an auditor's request, which a holder of the realm role
`aisolate-audit-approver` other than the requester approves (by default; with `platform.audit.openings.approvals: 1`
each request is approved as it is made, and its record says so). The key policy chosen at install decides how KMS
takes part in them.

- **By default** (the policy above), the backend's role may decrypt audit keys at any time, and the openings decide
  when it does: the backend unwraps the person's key on the first read within an approved opening, records the unwrap
  on the opening's record (`key_unwrapped`), and keeps the key in memory for at most five minutes. KMS logs every
  `Decrypt`.
- **Two-person approval enforced by KMS** (optional): leave out `AIsolateOpensAuditKeys` and add the approvers'
  statements below. Then, for each opening, an approver issues a grant with their own AWS identity, and retires it
  when the opening ends. AIsolate creates no grants; until a grant takes effect (up to five minutes), a read within
  the opening is 503 `waiting for the key service`, and a retired grant can also keep working for up to five
  minutes. A grant opens every audit line of that person for as long as it lives: the period and the scope are
  AIsolate's to enforce, so retire it promptly. The approvers' AWS role belongs to the people who hold the realm role
  `aisolate-audit-approver`. With `platform.audit.openings.approvals: 1` AIsolate asks no second person, and the
  grant is then the only one.

```json
    {
      "Sid": "AuditApproversGrantOneOpening",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-audit-approvers" },
      "Action": "kms:CreateGrant",
      "Resource": "*",
      "Condition": {
        "StringEquals": {
          "kms:GranteePrincipal": "arn:aws:iam::111122223333:role/aisolate-backend",
          "kms:GrantConstraintType": "EncryptionContextEquals",
          "kms:EncryptionContext:aisolate:purpose": "audit-text"
        },
        "ForAllValues:StringEquals": {
          "kms:GrantOperations": ["Decrypt"],
          "kms:EncryptionContextKeys": ["aisolate:subject", "aisolate:purpose"]
        },
        "Null": { "kms:EncryptionContext:aisolate:subject": "false" }
      }
    },
    {
      "Sid": "AuditApproversEndOpenings",
      "Effect": "Allow",
      "Principal": { "AWS": "arn:aws:iam::111122223333:role/aisolate-audit-approvers" },
      "Action": ["kms:ListGrants", "kms:RevokeGrant"],
      "Resource": "*"
    }
```

```bash
aws kms create-grant \
  --key-id arn:aws:kms:eu-west-2:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab \
  --grantee-principal arn:aws:iam::111122223333:role/aisolate-backend \
  --retiring-principal arn:aws:iam::111122223333:role/aisolate-audit-approvers \
  --operations Decrypt \
  --constraints '{"EncryptionContextEquals":{"aisolate:subject":"<subject>","aisolate:purpose":"audit-text"}}' \
  --name aisolate-opening-<opening id>
# when the opening ends
aws kms retire-grant --key-id arn:aws:kms:eu-west-2:111122223333:key/1234abcd-12ab-34cd-56ef-1234567890ab \
  --grant-id <the grant id create-grant answered>
```

`<subject>` is the person's `sub`, exactly: the opening's page in the AIsolate UI shows it as **Subject**. This grant
is what each opening needs.

## A development install

`platform.audit.text` is `sealed`, the default, or `clear`. With `clear` the airlock pods, gateways' included, write the
text of every audit line (the question, the answer, the grounding and each tool call's arguments, and a gateway's request
and answer) in clear, to stdout, to their buffer and to the backend, and ask for no key: the admin, the auditors and each space's developers read it, and the key directory and the
openings stay unused ([Audit, A development install](audit.md#a-development-install)). **Never set it on an install that
answers real people.** The chart refuses any value but exactly `sealed` or `clear` (`Clear`, `CLEAR`, ` clear` and `plain` among
them), headless installs included, so an unset or mistyped value never makes an install clear; the backend, the controller
and a pod refuse it at their start too.

- **The notice.** The AIsolate UI shows a warning above every page that cannot be dismissed: *This install does not seal
  audit text. Every question, answer and tool argument is kept in clear, and the admin, the auditors and each space's
  developers read it. Use it for development only.* Helm's notes print the same sentence on a `clear` install, and the
  backend logs one WARN at its start.
- **How a change reaches the pods.** The chart renders the value into the backend (`AISOLATE_AUDIT_TEXT`) and into the
  controller's settings (`audit.text`); the controller renders `AISOLATE_AUDIT_TEXT` into every airlock pod that has an
  ingest, `sealed` included, so once the controller has the new value, rendering each airlock again changes the pod template of every such airlock
  Deployment and each restarts once, as an upgrade that changes `conversations.url` does ([Upgrade](#upgrade)). A line already stored stays as
  it was written; the backend takes a sealed line in either install, and a clear line in a development install alone
  ([Configuration](configuration.md#backend)). A headless install has no backend: its pods write clear lines whatever the
  value says.
- **A switch back to `sealed`.** Until the controller has rendered every airlock again, a pod started while the install
  was clear still writes clear lines to its stdout and its buffer; the backend refuses them, but a SIEM that collects
  stdout keeps their text. Clear lines written before the switch stay as they were written, readable in the table
  and in the SIEM, since the table is append-only. To start sealing with no clear line in the table, use a fresh
  install, or call `DELETE /v1/spaces` after the switch: it removes every space with its airlocks and versions, and
  every audit line ([API](api.md#endpoints)). No reset reaches what a SIEM has already collected.

## Builders

With the AIsolate UI (`headless: false`) an admin can name a space's builders, who build versions in the AIsolate UI
from those a developer opened ([Build a version](build.md)). Four values bound what builders may start, each a
whole number of at least 1: the chart refuses to render anything else.

| Value | Default | Bounds |
|---|---|---|
| `platform.builder.maxDrafts` | 3 | The running drafts one builder may have in one space, those awaiting approval and any that is Invalid included |
| `platform.builder.maxPublished` | 20 | The published built versions one airlock may have, an Invalid one included |
| `platform.builder.idleDays` | 7 | The days a draft may run without an exchange or a tool call before it is stopped |
| `platform.builder.maxPromptChars` | 8000 | The longest prompt a builder may write |

Each built version runs its own pod pair, as every version does, so these limits are how an admin bounds the pods
builders start. The AIsolate UI's **Try it** opens the sample chat at `platform.frontend.chatUrl`, else the chart's chat when `platform.chat.enabled` is set, when `platform.frontend.chatUrl` is not set (that value wins) ([Configuration](configuration.md#clients)); without either a row offers the endpoint to copy.

## Upgrade

**The AIsolate UI and the chat read their addresses from the pod.** Up to 0.1.58 their addresses were build
arguments, baked into images each install built itself. Each build argument now has a home in the chart's values:

| Build argument | Now |
|---|---|
| `NEXT_PUBLIC_TRACE_URL` | `platform.frontend.traceUrl` |
| `NEXT_PUBLIC_OIDC_CLIENT_ID`, when not `aisolate-ui` | `platform.frontend.oidcClientId` |
| `NEXT_PUBLIC_CHAT_URL`, for a chat outside the chart | `platform.frontend.chatUrl` |
| `NEXT_PUBLIC_AISOLATE_DOCS_URL`, `NEXT_PUBLIC_AISOLATE_SOURCE_URL` | `platform.frontend.docsUrl`, `platform.frontend.sourceUrl` |
| `NEXT_PUBLIC_AISOLATE_AIRLOCK_ID` | `platform.chat.airlockId` |

The backend's address (`NEXT_PUBLIC_AISOLATE_URL` of the UI) and the operators' provider (`NEXT_PUBLIC_OIDC_AUTHORITY`)
come from the hosts the chart serves and trusts: check that they are the ones the old image was built with. The chat's
release address comes from `platform.ingress.publicUrl`. On an `https://` release every address must be `https:`, the
links of the table included: the UI refuses an `http:` one at start, so the chart refuses to render an `http://`
`traceUrl`, `chatUrl`, `docsUrl` or `sourceUrl` there. Two cases:

- **You keep building your own images.** An image built from 0.1.58 or older ignores the new variables and keeps what
  it was built with, so it works under the chart release that pins 0.1.59 as it did. An image built from the new
  source ignores every build argument and takes the chart's values: a client id other than `aisolate-ui`, a trace
  link, a chat elsewhere, docs and source links and a preselected airlock are lost until you move them to the values
  of the table. A pod without the new variables does not start, and its log names the variable and the build
  argument it replaces. The UI's and the chat's `registry` was empty and is now `docker-public.sonatype.reportix.com`:
  if you left it empty and named your registry in `repository`, or load your images locally, set `registry: ""` or
  name your registry in `registry`.
- **You move onto the published images.** Drop `platform.frontend.image` and `platform.chat.image` from your values:
  the installer's own image values win over the chart's pins, so only then do the pins apply. Move each build argument
  of the table.

Without the chart (`docker run`), set the variables of [Configuration](configuration.md#clients).

`helm upgrade` runs the backend's migrations at its start. For builders they add columns to the table of versions
(`opened`, `built_from`, `built_by`, `state`, `testers`, `invalid_reason`, `publication_note`, `review_note` and
`running_since`) and the table `version_events`, the record of building
([Security](security.md#the-record-of-building)); every version that exists keeps what it was. For conversations they
add the tables `conversations`, `conversation_exchanges` and `conversation_events`
([Security](security.md#conversations)), after builders' own. For gateways they add the column `model_id` to the audit
table and replace its checks on `event` and `outcome` in one statement, which holds the audit table and each of its
partitions under an exclusive lock while PostgreSQL checks every stored line against the new checks: until that scan
ends the backend does not start, and no line is written or read (the pods keep theirs in their buffers). On a large
trail, upgrade at a quiet hour.

**On an install upgraded from a release without builders, apply the CRDs before you name the first builder.** Helm
installs a chart's `crds/` on the first install only and never changes them afterwards, so an upgraded cluster still
holds the older `AirlockVersion` definition, which does not know `spec.draft`. Apply the chart's CRDs, the files of
`chart/crds/` in the chart's repository at the tag of the release you upgrade to, with
`kubectl apply --server-side --force-conflicts -f chart/crds`. Until you do, the API server drops `spec.draft` in
silence, and a draft the cluster applied without it would answer everyone its airlock admits. The backend does not let
that happen: it tries each draft on the cluster as a dry run first, keeps it out when the answer would lose its testers,
and removes what the cluster held under its name. Every write in such a space, a developer's as a builder's, then
answers `AIsolate-Cluster: not applied` with `AIsolate-Cluster-Reason: definition-drops-draft`, and the AIsolate UI
says that the space's drafts are kept out until the admin applies this release's definitions; the drafts stay in the
backend's database, and they run once the CRDs are applied and the space is applied again, by the next save or the
backend's five-minute resync. Upgrade the controller with the backend too: a controller older than the backend renders a draft
without its testers ([Residual risks](security.md#residual-risks)).

Apply the CRDs in the same way before the upgrade that brings conversations: until the `Airlock` definition lists
`spec.conversations`, no airlock keeps anything. That upgrade, with the AIsolate UI, also gives the controller the
backend's conversation URL (`conversations.url`), which changes the pod template of every version's airlock
Deployment, so every version's airlock pod restarts once. The Deployment's strategy is `Recreate`: the old pod stops
before the new one starts, and the airlock answers nothing meanwhile ([The pods of an
airlock](configuration.md#the-pods-of-an-airlock)).

Apply the CRDs in the same way before you name the first tool caller. The release that brings the door to an airlock's
tools adds `spec.access.toolCallers` to the `Airlock` definition, and an older definition drops it in silence: the door
then stays closed (404), which is safe, but no airlock opens it until the definitions are applied and the airlock is
applied again. The migration also lets the audit table take `tool_call` lines.

The same upgrade gives the controller `platform.tools.callsPerMinute` (default 30), and **the controller refuses to
start when it is below 1 or below `platform.airlock.replicas`** (`platform.tools.callsPerMinute is at least
platform.airlock.replicas, 3, not 2`), whether or not any airlock opens a door, so that a version's airlock pods, each
admitting its share, together never pass the figure ([Configuration](configuration.md#controller)): an install that runs
more than 30 airlock replicas raises the limit before it upgrades. The chart refuses the same at render. Every chat
version's airlock pods carry `AISOLATE_TOOLS_CALLS_PER_MINUTE` and `AISOLATE_TOOLS_PODS`, a gateway's pods neither, and
a change of the limit or of `platform.airlock.replicas` restarts them (`Recreate`: the airlock answers nothing
meanwhile). Naming the first tool callers adds no variable, but it changes the airlock's documents, so the pods of its
versions restart once ([Configuration, The door to the tools](configuration.md#network-and-egress)).

Apply the CRDs in the same way before the upgrade that brings lending: until the `Airlock` definition lists
`spec.lending`, the API server drops the block in silence. That upgrade also changes the pod template of every chat
version (a port, a volume, a mount and the lending directory's variable; a chat version whose airlock names no tool
callers also gains the two limit variables, which a version with a door already had), so each chat version's pods
restart once, under the same `Recreate` strategy ([Configuration, Lending](configuration.md#lending)).

**With the chart's Keycloak and its demo cast, chart 0.2.20 adds the demo machine client `reporting`** to the users
realm, for a gateway's on-behalf-of opt-in, its secret the key `reporting-secret` of Keycloak's Secret. The Secret
`keycloak` the chart generates gains the key on the upgrade; an install that names `platform.keycloak.existingSecret`
with `platform.keycloak.demoUsers` adds `reporting-secret` to its Secret before it upgrades, or Keycloak's pod cannot
start. Keycloak imports a realm only when it does not exist yet, so an install whose users realm is already imported
does not gain the client from the upgrade: create `reporting` in Keycloak's admin console (confidential, client
credentials alone with a service account, the `aisolate` client scope among its defaults) and set its secret to the
Secret's `reporting-secret`, or delete the claim `keycloak` to import the realms again.

**Going back to a release without builders.** Flyway lets an older backend start on a database a newer one migrated,
and a backend older than the release that brought builders does not know built versions: it applies every one of them,
stopped and withdrawn ones included, as an ordinary version without code that answers everyone its airlock admits (one
that chose tools is held back by the controller, as a version without code that lists tools is). It also writes them
over what this release applied, so their testers are gone even under this release's controller. So before an older
backend starts:

1. To keep this database, withdraw every built version first, on the Build page or with
   `POST /v1/spaces/{space}/build/versions/{airlock}/{version}/withdraw` as the admin: the record keeps who ended each,
   and the backend takes them out of the cluster.
2. Stop the backend, and note the names of the built versions' `AirlockVersion` resources, the rows
   `built_from IS NOT NULL`:

   ```bash
   kubectl -n aisolate scale deployment/backend --replicas=0
   kubectl -n aisolate exec deployment/db -- psql -U aisolate -d aisolate -At \
     -c "SELECT airlock_id || '-' || version FROM airlock_versions WHERE built_from IS NOT NULL" > built-versions.txt
   ```

3. Either restore the database's backup from before the upgrade, which holds no record of building (what was recorded
   since is lost with it, and so is every conversation kept since), or delete the built versions' rows, which no other
   row refers to; the record stays:

   ```bash
   kubectl -n aisolate exec deployment/db -- psql -U aisolate -d aisolate \
     -c "DELETE FROM airlock_versions WHERE built_from IS NOT NULL"
   ```

4. Delete their `AirlockVersion` resources, which an older backend never removes, then roll the backend and the
   controller back together:

   ```bash
   xargs -r kubectl -n aisolate delete airlockversion --ignore-not-found < built-versions.txt
   ```

**Never apply an older definition of `AirlockVersion` under a running backend while drafts exist**, a chart's `crds/`
of an older release included. The API server then drops the drafts' tester lists from what it holds, and a draft the
controller renders again answers everyone its airlock admits until the backend's next sync of its space removes it
([Residual risks](security.md#residual-risks)). Have every draft stopped or withdrawn first, or stop the backend and
delete the drafts' `AirlockVersion` resources, then apply the older definitions.

## Verify

```bash
kubectl -n aisolate get spaces,airlocks
helm test aisolate --namespace aisolate
```

`helm test` proves from inside the cluster that an airlock pod and an MCP server are unreachable except through the
ingress. A lending version's airlock pod also opens its lending port, 8082, to the airlock pods of its borrowers
([Security, Lending between airlocks](security.md#lending-between-airlocks)), and the test probes that port for the
airlock pod Services the chart's `test.lendingServices` lists (`<space>-<airlock>-<version>-airlock`, none by
default, so no probe is made until you name one). From the test pod, which is no borrowing airlock's pod, nothing may
answer at `http://<service>:8082/lending/mcp`: an answer of any kind, a 404 included, fails the test, since it proves
the NetworkPolicy of that port is not enforced. A Service that is not present is skipped.
