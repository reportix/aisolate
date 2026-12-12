# Release to a headless install

A headless install runs no AIsolate UI and no backend. Its documents are the release: the admin writes them,
creates the Secrets they name, maps their hosts, validates them and applies them through the organisation's own review. The merge
request is the review, the apply is the release, the git history is the record. AIsolate stores no approval
state. The same controller renders the same pods as in an install with the AIsolate UI. The last section, for
maintainers, is [how AIsolate itself is released](#how-aisolate-itself-is-released).

## Write the documents

`<space>.yaml` in the organisation's deployment repository: the `Space`, `Airlock` and `AirlockVersion`
documents, with URLs and Secret names, never a credential ([Example documents](documents.md#example-documents)).
A version's code is not in them: the pods fetch it from
the backend at start ([Where an airlock's code comes from](security.md#where-an-airlocks-code-comes-from)), so a
headless install, which has no backend, runs versions without code only; one with code does not start.

## Create the Secrets

One per `secretRef` the documents name, on the space or an airlock, with the keys `username` and
`password`:

```bash
kubectl create secret generic <secretRef> --namespace aisolate \
  --from-literal=username=<user> --from-literal=password=<password>
```

The `secretRef` of an airlock's tool server ([Documents](documents.md#an-airlocks-tool-servers)) names a Secret with the
one key `clientSecret`, the secret of that tool server's client. Only a connector that names
the tool server needs it, and only the pods of a connector that names it are given it:

```bash
kubectl create secret generic <secretRef> --namespace aisolate \
  --from-literal=clientSecret=<client secret>
```

Apply it before the connector, or in the same pipeline: a connector whose Secret is absent, or holds no `clientSecret`,
is held back ([What the controller checks](#what-the-controller-checks)).

## Map the hosts

The host of every LLM URL and data source URL the `Global`, a space or an airlock names is in
`platform.egress.hosts` with its NetworkPolicy peer, or on `platform.egress.proxy.domains`. See the
[chart README](https://github.com/reportix/aisolate-chart/blob/main/chart/README.md). So is the host of a tool server's
`url` that a connector names. Map it in `platform.egress.hosts` rather than proxy it: a tool server is one of the
organisation's own servers, inside its network, and the egress proxy's one domain list serves every pod that reaches it,
so a connector whose tool server's host is proxied reaches every proxied domain, the model hosts included ([Security,
Residual risks](security.md#residual-risks)).

## Validate the documents

```bash
docker run --rm -v "$PWD:/release:ro" docker-public.sonatype.reportix.com/aisolate/airlock:X.Y.Z validate /release
```

The command parses the directory, prints every problem and exits 1 or 0 before the application starts. It
skips documents of other API groups. The
rules are in [Validation](documents.md#validation).

## Apply

`kubectl apply -f <space>.yaml`, Argo CD or Flux.

## Check status

```bash
kubectl -n aisolate get spaces,airlocks,airlockversions
kubectl -n aisolate describe airlockversion hr-v1
kubectl -n aisolate logs deploy/acme-hr-v1-airlock
```

An `AirlockVersion` is `Pending` until both of its pods rolled out, then `Ready`, or `Invalid` with its
problems. `kubectl get airlockversions` shows each one's airlock, version name, state, ready airlock pods and
revision. An `Airlock` and a `Space` report whether their release is valid, and list each of their versions
the controller holds back (`AirlockVersion <name> is held back: …`); an `Airlock` without a version renders
nothing and is `Ready`.

## What the controller renders

Per `AirlockVersion`, everything owned by it, named as [Names, ids and revision](documents.md#names-ids-and-revision)
lists:

- A version with code fetches it from the backend by `jar.digest` and refuses to start on any other bytes or a
  failed fetch; without a backend (headless) it does not start. A version without code fetches nothing.
- A connector ([Documents](documents.md#a-connectors-document)) is its airlock pod alone, with the Service on the
  lending port and no Ingress, given its tool server's address, audience and client and the client's secret from the
  Secret `secretRef` names ([Configuration](configuration.md#a-connector-pod)). It serves the lending entry
  ([Connectors](connectors.md)).
- A version gets an MCP server only when it has code and lists a tool of its own in `tools`; a borrowed tool
  (`<airlock>/<tool>`) is not its own.
- Once per namespace, owned by every `Space` so they go with the last one: discovery, `aisolate-discovery`.
- Per `Airlock`, one Secret `lending.<lender>.<borrower>` for each lending that holds, owned by the lending `Airlock`
  and not by a version ([Configuration, Lending](configuration.md#lending)).
- With `platform.observability.otlpEndpoint` set, both pods get it as `MANAGEMENT_OTLP_TRACING_ENDPOINT` and
  send their traces there ([Observability](observability.md#traces)).

## What the controller checks

Each space is its own release: the `Space`, the `Airlock`s that name it and their `AirlockVersion`s. A problem
holds back its own scope and says why on the resource it names: an invalid `AirlockVersion` is held back while
its siblings run on, an invalid `Airlock` holds back its versions, and only a problem of the `Space` or of the
install's settings holds back the whole space. So removing a role from a `Space` reaches every valid version
even while another is broken. The problems:

- a problem the loader finds ([Validation](documents.md#validation));
- a gateway in an install without the backend (`a gateway needs AIsolate's backend, which keeps its audit lines whole;
  this install has none`): a gateway's lines are kept whole by the backend alone, its stdout copy holding digests;
- a data source a version resolves without its URL or its `secretRef`;
- a connector whose tool server's host is neither mapped nor proxied
  (`AirlockVersion archive-v1: toolServers[archive].url: the host archive.internal.example is not allowed: the admin
  maps it in platform.egress.hosts or proxies it in platform.egress.proxy.domains`), or whose tool server has no
  `secretRef` (`AirlockVersion archive-v1: toolServers[archive].secretRef is required`); only the tool server it names
  is checked, never its airlock's others;
- a connector, on an install without a backend, whose tool server's Secret is absent or holds no non-empty
  `clientSecret` (`AirlockVersion archive-v1: toolServers[archive].secretRef: no Secret <name> with a clientSecret in
  the namespace`). The version is `Invalid`, nothing of it runs, and the controller looks again every 30 seconds, so a
  Secret that a pipeline applies after the version is seen is picked up within 30 seconds without anything else
  changing. The version stays its airlock's lending version: each borrower keeps its entry and its egress rule toward a
  pod that does not run, and the borrower's calls fail as a lender that does not answer (`lender_unreachable`) until the
  Secret exists. On an install with a backend the Secret is not checked today, and a pod whose Secret is absent waits
  unstarted: the version stays `Pending` and its status does not say why, while the pod's own status
  (`CreateContainerConfigError`) and its events name the missing Secret. The backend will write the Secret in a later
  release;
- a host, of an LLM URL or of a data source URL a version, its airlock or its space defines, neither mapped in
  `platform.egress.hosts` nor proxied. Such a host of a global entry is a problem on the `Global`'s status
  instead, and that entry is left out of every version's catalog, so one global typo stops no space; a version
  whose main LLM it is is held back;
- a Bedrock model a version, its airlock or its space defines whose model id `platform.llms.bedrock.crossRegion`
  does not admit (`llms[<id>].model: <model> is a global profile, which platform.llms.bedrock.crossRegion
  geography does not admit`), after its host's problem when it has one. Such a global model is a problem on the
  `Global`'s status instead and is left out of every version's catalog; a version whose main LLM it is is held
  back;
- a `jar.digest` that is not `sha256:`;
- a `platform.observability.otlpEndpoint` whose host is neither mapped nor proxied;
- a Service name over 63 characters.

A held-back version fails closed: the controller deletes everything it owns, so it serves no one until it is
valid again.

## Roll back

Apply the previous documents; the controller rolls the pods back.

## Retire an airlock

Delete its `Airlock`. A deleted `Airlock` takes its ConfigMap, Services,
routes, policies and token Secrets along by owner reference. Delete with them the Secrets the deleted documents
name.

## See what ran

Every airlock pod logs each exchange: `exchange_start`, `handlers_resolved`, `handler_ran`, `tool_called`
(with the row count and the evidence id; `passages=<n>` instead of the row count for a connector's passages),
`verifier_ran` (with the verdict), `exchange_done`; at start,
`config_loaded` with the revision. A refusal's reason is logged at WARN. The pod also writes the audit trail, one JSON line
per exchange and per refused request on its own logger `aisolate.audit` to stdout
([Audit trail](security.md#audit-trail), [Audit](audit.md)). Logs name handlers and count rows, and a
connector's passages as passages; they carry no rows, no passages and no token.

## How AIsolate itself is released

AIsolate's version is `version=` in `gradle.properties`; every merge request raises it. Every merge to `main`
publishes the images to Reportix's internal registry as `<version>-<sha10>`, the version and the commit's first
ten hex digits. A Maintainer releases a merged commit by tagging it with the bare version, `X.Y.Z`, equal to
`version=`: the tag publishes the images as `docker-public.sonatype.reportix.com/aisolate/<app>:X.Y.Z`, `<app>`
being `backend`, `controller`, `airlock`, `tool-server`, `airlock-python`, `tool-server-python`, `keycloak`
(Keycloak with AIsolate's login themes), `ui` or `chat`: nine images. The AIsolate UI and the chat hold no address of an
install: they read theirs from the pod when they start ([Configuration](configuration.md#clients)), so the release
builds each from `apps/frontend/Dockerfile` and `apps/chat/Dockerfile` without build arguments.

The tag's pipeline also builds the Windows CLI installer from source on the Windows runner
(`cli-windows-installer`: a GraalVM native image, then NSIS) and the Linux CLI archive on the Linux runners
(`cli-linux-archive`: the native image and the licence in `aisolate-cli-linux-x64.tar.gz`), and creates the
tag's GitLab Release with `aisolate-cli-installer.exe`, `SHA256SUMS`, `aisolate-cli-linux-x64.tar.gz` and its
`.sha256` as asset links to those jobs' artifacts, which never expire on a tag.

### The release notes

The Release's page is `docs/releases/<version>.md`, written before the tag and merged with the last change of
the release: highlights, the downloads table, the images, what an upgrade means, the documentation links. The
`gitlab-release` job reads it as the Release's description; the GitHub mirror's release gets the same text
(`gh release create X.Y.Z --notes-file docs/releases/X.Y.Z.md …`). A tag without its file fails the job.

### Signing

The tag's Windows installer and the binary inside it are Authenticode-signed through Azure Trusted Signing with
the `sign` dotnet CLI, the way skye/platform/desktop signs its installers; the job fails on a tag when the
signing variables are missing, so a release is signed or not made. The six are instance-level variables of the
GitLab, shared with Skye: `TRUSTED_SIGNING_ENDPOINT`, `TRUSTED_SIGNING_ACCOUNT`, `TRUSTED_SIGNING_PROFILE`,
`AZURE_TENANT_ID`, `AZURE_CLIENT_ID` and `AZURE_CLIENT_SECRET`. Branch builds stay unsigned, except
`cli-windows-installer-signed-manual`, a signed build to try by hand. The Linux archive is not signed: nothing
on Linux checks a signature on a tarball, and the release serves the archive and its checksum over HTTPS.

### The macOS installer

No macOS runner exists, so a maintainer builds the `.pkg` on a Mac from the tag's checkout and attaches it to the
same release with its checksum:

```bash
git checkout X.Y.Z
GRAALVM_HOME=<GraalVM 25 home> ./gradlew :apps:cli:createMacosInstaller
cd apps/cli/build && shasum -a 256 aisolate-cli-installer.pkg > aisolate-cli-installer.pkg.sha256
glab release upload X.Y.Z aisolate-cli-installer.pkg aisolate-cli-installer.pkg.sha256
```

### The GitHub mirror

The mirrored release carries the same assets, published by a maintainer: download the six files from the GitLab
Release and `gh release create X.Y.Z --repo reportix/aisolate --title "AIsolate X.Y.Z" --notes-file docs/releases/X.Y.Z.md
aisolate-cli-installer.exe SHA256SUMS aisolate-cli-linux-x64.tar.gz aisolate-cli-linux-x64.tar.gz.sha256
aisolate-cli-installer.pkg aisolate-cli-installer.pkg.sha256`. The CLI guide links the mirror's latest release.

`./gradlew :apps:controller:syncCrds` writes the CRDs into `crds/` from the controller's resource classes; a
change to those classes commits the regenerated files with it. The chart is released on its own, with a version
of its own, in [`aisolate-chart`](https://github.com/reportix/aisolate-chart): its `scripts/sync-app.sh` sets the chart's
`appVersion` and copies `crds/` from the tag of a release `X.Y.Z`, and the pipeline's `release-deploy` and
`chart-prepare-release` pin the images by tag (`digest` stays the installer's choice and wins).
