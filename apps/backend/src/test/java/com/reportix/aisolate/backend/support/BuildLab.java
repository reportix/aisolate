package com.reportix.aisolate.backend.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.domain.builder.BuildFormDTO;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import com.reportix.aisolate.plugins.testing.PluginJars;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * What the builders' tests share, over the backend of the class that makes one: the space build-lab
 * with its people (jasmine develops it; guest and the auditor build in it; andrew is the admin), an
 * airlock of its own for each test with a version deployed and opened for building, the calls those
 * people make on the building routes, a built version written in a state by SQL, and the audit
 * lines a version's pod hands over.
 */
public final class BuildLab {

  public static final String SPACE_ID = "build-lab";

  public static final String SPACE = "/v1/spaces/" + SPACE_ID;

  public static final String GUEST = "guest@example.com";
  public static final String AUDITOR = "auditor@example.com";

  /** A space with its developer, its builders, a granite of its own and the tools' data source. */
  public static final String A_SPACE =
      """
      {"id":"%1$s","name":"%1$s",
       "developers":["jasmine@example.com"],"builders":[%2$s],
       "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"}],
      """;

  /** Three tools: the HR plugin's two and the payroll plugin's one, all reading acme_hr. */
  public static final byte[] CODE =
      PluginJars.buildJar(PluginJars.compile(PluginJars.HR_TOOLS, PluginJars.PAYROLL_TOOLS));

  /**
   * A version of an airlock: it lists two of the three tools its code publishes, answers with the
   * model the third argument names and defines a model for itself alone under the id the fourth
   * names.
   */
  public static final String PROJECT =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: %1$s-%2$s}
      spec:
        airlock: %1$s
        version: %2$s
        description: Answers HR questions.
        llm: %3$s
        prompt: You are the HR assistant.
        tools: [read_records, export_payslips]
        llms:
          - {id: %4$s, provider: ollama, url: "http://ollama:11434", model: "mistral-small3.2"}
      """;

  /** The airlock's own models: qwen, and a granite of its own before the space's. */
  public static final String AIRLOCK =
      """
      {"id":"%s","name":"HR assistant",
       "llms":[{"id":"qwen","provider":"ollama","url":"http://ollama:11434","model":"qwen3.6:27b-q4_K_M"},
               {"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:3b"}]}
      """;

  /** What a built row holds as its definition: a model, a prompt, a tool, nothing of its own. */
  public static final String DEFINITION =
      """
      {"llm":"qwen","prompt":"You answer about contracts.","tools":["read_records"],
       "context_preparators":[],"memory_handlers":[],"verifiers":[],"llms":[]}
      """;

  /** The two tools v1 lists. */
  public static final List<String> BOTH_TOOLS = List.of("read_records", "export_payslips");

  /** Why a version choosing export_payslips no longer fits v1 once it is deployed without it. */
  public static final String PAYSLIPS_GONE = "tools: export_payslips is not a tool v1 offers";

  /** The HR plugin alone: read_records and aggregate_records, and no export_payslips any more. */
  public static final byte[] CODE_WITHOUT_PAYSLIPS = PluginJars.buildPluginJar(PluginJars.HR_TOOLS);

  /** v1 of an airlock as its developer deploys it once export_payslips is gone. */
  public static final String PROJECT_WITHOUT_PAYSLIPS =
      """
      apiVersion: aisolate.dev/v1
      kind: AirlockVersion
      metadata: {name: %1$s-v1}
      spec:
        airlock: %1$s
        version: v1
        description: Answers HR questions.
        llm: granite
        prompt: You are the HR assistant.
        tools: [read_records]
      """;

  /**
   * What eric asks of a version, and the answer he is given: the text of the exchange line in the
   * vectors both airlock runtimes share, which holds both sealed and neither in clear.
   */
  public static final String QUESTION = "What is my gross salary?";

  public static final String ANSWER = "Your gross salary is 78,000 EUR.";
  public static final String ASKER = "eric@example.com";

  /**
   * The tools' data source, as the last field of a space's form. It names its Secret, which only a
   * backend without a cluster takes.
   */
  public static final String DATA_SOURCE =
      """
      "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                       "secret_ref":"%s-ds-acme-hr-abc123"}]
      """;

  /**
   * The same data source bringing its login, which a backend with a cluster keeps as a Secret
   * there: it takes no name of a Secret it did not give out itself.
   */
  private static final String DATA_SOURCE_WITH_LOGIN =
      """
      "data_sources":[{"id":"acme_hr","url":"jdbc:postgresql://acme-db:5432/hr",
                       "username":"reader","password":"hunter2"}]
      """;

  private static final JsonMapper JSON = JsonMapper.builder().build();

  public final String jasmine = Tokens.forOperator("jasmine", "password");
  public final String guest = Tokens.forOperator("guest", "password");
  public final String auditor = Tokens.forOperator("auditor", "password");
  public final String andrew = Tokens.forOperator("andrew", "password");

  private final IntSupplier port;
  private final Supplier<JdbcClient> db;
  private final boolean cluster;

  /**
   * A test class makes its lab with its own fields, before Spring fills them in: the port and the
   * database are asked for when a call needs them, never earlier.
   *
   * @param cluster whether the backend applies what it saves to a cluster
   */
  public BuildLab(IntSupplier port, Supplier<JdbcClient> db, boolean cluster) {
    this.port = port;
    this.db = db;
    this.cluster = cluster;
  }

  /** The lab of a backend without a cluster. */
  public BuildLab(IntSupplier port, Supplier<JdbcClient> db) {
    this(port, db, false);
  }

  /**
   * The admin's part, once per class: a model for all of AIsolate, and build-lab with its
   * developer, its two builders, a granite of its own, a model no airlock of it defines and the
   * data source the tools read.
   */
  public void createTheSpace() {
    created(
        andrew,
        "/v1/llms",
        """
        {"id":"oss","provider":"ollama","url":"http://ollama:11434","model":"gpt-oss:20b"}
        """);
    created(
        andrew,
        "/v1/spaces",
        """
        {"id":"build-lab","name":"Build lab",
         "developers":["jasmine@example.com"],
         "builders":["guest@example.com","auditor@example.com"],
         "llms":[{"id":"granite","provider":"ollama","url":"http://ollama:11434","model":"granite4.1:8b"},
                 {"id":"gemma","provider":"ollama","url":"http://ollama:11434","model":"gemma3:4b"}],
        """
            + dataSource(SPACE_ID)
            + "}");
  }

  /** The tools' data source as this backend takes it, as the last field of the space's form. */
  public String dataSource(String space) {
    return cluster ? DATA_SOURCE_WITH_LOGIN : DATA_SOURCE.formatted(space);
  }

  /**
   * After each test. The limit counts what a builder runs in a space, and build-lab is every
   * test's: what one test left running would stand in the next one's way. A stopped version counts
   * for nothing.
   */
  public void stopWhatRunsInTheSharedSpace() {
    stopWhatRunsIn(SPACE_ID);
  }

  /** {@link #stopWhatRunsInTheSharedSpace}, in a space a test class shares among its tests. */
  public void stopWhatRunsIn(String space) {
    db.get()
        .sql(
            "UPDATE airlock_versions v SET state = 'stopped' FROM airlocks a WHERE a.id ="
                + " v.airlock_id AND a.space_id = ? AND v.state IN ('draft', 'awaiting_approval')")
        .param(space)
        .update();
  }

  /** An airlock of its own in the space, its v1 deployed with the three tools' code. */
  public String deployedAirlock(String space, String bearer) {
    String airlock = unique();
    created(bearer, "/v1/spaces/" + space + "/airlocks", AIRLOCK.formatted(airlock));
    deployed(space, airlock, "v1", bearer);
    return airlock;
  }

  /** An airlock of its own in build-lab, its v1 deployed and opened for building. */
  public String openedAirlock() {
    String airlock = deployedAirlock(SPACE_ID, jasmine);
    assertThat(setOpened(SPACE_ID, airlock, true).statusCode()).isEqualTo(200);
    return airlock;
  }

  /** The version deployed onto the airlock: it answers with granite and defines mistral. */
  public void deployed(String space, String airlock, String version, String bearer) {
    HttpResponse<String> deployed =
        deploy(space, PROJECT.formatted(airlock, version, "granite", "mistral"), bearer);
    assertThat(deployed.statusCode()).as(deployed.body()).isEqualTo(200);
  }

  /** A deploy of the project file with the three tools' code. */
  public HttpResponse<String> deploy(String space, String project, String bearer) {
    return deploy(space, CODE, project, bearer);
  }

  public HttpResponse<String> deploy(String space, byte[] code, String project, String bearer) {
    Map<String, Object> parts = new LinkedHashMap<>();
    parts.put("jar", new Http.FilePart("project.jar", code));
    parts.put("documents", project);
    return send(
        Http.multipart(
            HttpRequest.newBuilder(uri("/v1/spaces/" + space + "/deploy")), "POST", parts),
        bearer);
  }

  /** v1 of the airlock in build-lab deployed again with the HR plugin's code alone. */
  public HttpResponse<String> deployWithoutPayslips(String airlock, String bearer) {
    return deploy(
        SPACE_ID, CODE_WITHOUT_PAYSLIPS, PROJECT_WITHOUT_PAYSLIPS.formatted(airlock), bearer);
  }

  /** jasmine's switch, on v1 of the airlock addressed through the space. */
  public HttpResponse<String> setOpened(String space, String airlock, boolean opened) {
    return setOpened(jasmine, space, airlock, "v1", opened);
  }

  public HttpResponse<String> setOpened(
      String bearer, String space, String airlock, String version, boolean opened) {
    return putOpened(bearer, space, airlock, version, "{\"opened\":" + opened + "}");
  }

  public HttpResponse<String> putOpened(
      String bearer, String space, String airlock, String version, String body) {
    return send(
        HttpRequest.newBuilder(
                uri(
                    "/v1/spaces/"
                        + space
                        + "/airlocks/"
                        + airlock
                        + "/versions/"
                        + version
                        + "/opened"))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body)),
        bearer);
  }

  /** v1 of the airlock in build-lab, as its developer reads it. */
  public JsonNode version(String airlock) {
    return version(airlock, "v1");
  }

  /** A version of the airlock in build-lab, as its developer reads it on the versions' route. */
  public JsonNode version(String airlock, String version) {
    HttpResponse<String> response =
        get(jasmine, SPACE + "/airlocks/" + airlock + "/versions/" + version);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body());
  }

  /**
   * What a builder sends to build {@code name} from v1 of the airlock: a model the airlock defines,
   * a prompt of their own, one of the two tools v1 lists and one tester.
   */
  public static BuildFormDTO form(String airlock, String name) {
    return new BuildFormDTO(
        airlock,
        "v1",
        name,
        "Summer contracts.",
        "qwen",
        "You answer about summer contracts.",
        List.of("read_records"),
        List.of("eric@example.com"));
  }

  public static String versionsOf(String space) {
    return "/v1/spaces/" + space + "/build/versions";
  }

  public HttpResponse<String> build(String bearer, String space, BuildFormDTO form) {
    return send(
        HttpRequest.newBuilder(uri(versionsOf(space)))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(form))),
        bearer);
  }

  /** The draft the form builds in build-lab, as the build answers it. */
  public JsonNode built(String bearer, BuildFormDTO form) {
    HttpResponse<String> response = build(bearer, SPACE_ID, form);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
    return JSON.readTree(response.body());
  }

  /** A save of the built version of build-lab the form names, sent with the page it was read at. */
  public HttpResponse<String> save(String bearer, BuildFormDTO form, JsonNode readAt) {
    return save(bearer, SPACE_ID, form.airlockId(), form.version(), form, readAt);
  }

  /**
   * @param readAt the version as read before the save, for its {@code If-Match}; null sends none
   */
  public HttpResponse<String> save(
      String bearer,
      String space,
      String airlock,
      String version,
      BuildFormDTO form,
      JsonNode readAt) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(uri(versionsOf(space) + "/" + airlock + "/" + version))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(form)));
    if (readAt != null) {
      request.header("If-Match", "\"" + readAt.path("updated_at").asString() + "\"");
    }
    return send(request, bearer);
  }

  /** A built version of build-lab on the building route, as the caller is answered. */
  public HttpResponse<String> read(String bearer, String airlock, String version) {
    return get(bearer, versionsOf(SPACE_ID) + "/" + airlock + "/" + version);
  }

  /** The names of the built versions the caller lists for the airlock in build-lab. */
  public List<String> listed(String bearer, String airlock) {
    HttpResponse<String> response = get(bearer, versionsOf(SPACE_ID) + "?airlock=" + airlock);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    return JSON.readTree(response.body())
        .valueStream()
        .map(entry -> entry.path("version").asString())
        .toList();
  }

  /**
   * A step that moves a built version of build-lab between its states, as the caller takes it.
   *
   * @param step {@code ask}, {@code approve}, {@code refuse}, {@code stop}, {@code restart} or
   *     {@code withdraw}
   * @param note sent as {@code {"note": …}}; null sends no body
   */
  public HttpResponse<String> step(
      String bearer, String airlock, String version, String step, String note) {
    return step(bearer, SPACE_ID, airlock, version, step, note);
  }

  /** {@link #step} through the space named, which need not be the airlock's own. */
  public HttpResponse<String> step(
      String bearer, String space, String airlock, String version, String step, String note) {
    String path = versionsOf(space) + "/" + airlock + "/" + version + "/" + step;
    return note == null
        ? send(HttpRequest.newBuilder(uri(path)).POST(HttpRequest.BodyPublishers.noBody()), bearer)
        : post(bearer, path, JSON.writeValueAsString(Map.of("note", note)));
  }

  /**
   * An approval of the version as the reviewer reads it now, as the review page sends it: with the
   * {@code updated_at} of that reading as its {@code If-Match}.
   */
  public HttpResponse<String> approve(String bearer, String airlock, String version) {
    HttpResponse<String> read = read(bearer, airlock, version);
    assertThat(read.statusCode()).as(read.body()).isEqualTo(200);
    return approve(bearer, airlock, version, JSON.readTree(read.body()));
  }

  /**
   * @param readAt the version as the reviewer read it, for its {@code If-Match}; null sends none
   */
  public HttpResponse<String> approve(
      String bearer, String airlock, String version, JsonNode readAt) {
    return approve(bearer, SPACE_ID, airlock, version, readAt);
  }

  /** {@link #approve(String, String, String, JsonNode)} through the space named. */
  public HttpResponse<String> approve(
      String bearer, String space, String airlock, String version, JsonNode readAt) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(uri(versionsOf(space) + "/" + airlock + "/" + version + "/approve"))
            .POST(HttpRequest.BodyPublishers.noBody());
    if (readAt != null) {
      request.header("If-Match", "\"" + readAt.path("updated_at").asString() + "\"");
    }
    return send(request, bearer);
  }

  /** {@link #step} where it is the test's setup, which must go through: the version answered. */
  public JsonNode stepped(String bearer, String airlock, String version, String step, String note) {
    HttpResponse<String> response = step(bearer, airlock, version, step, note);
    assertThat(response.statusCode()).as(step + ": " + response.body()).isEqualTo(200);
    return JSON.readTree(response.body());
  }

  /**
   * A built version written in a state, as the building steps would leave it: running since now,
   * its builder its only tester while it is a draft, and after it was stopped, since a stop keeps
   * the testers for a restart.
   */
  public void builtRow(String airlock, String version, String from, String by, String state) {
    db.get()
        .sql(
            "INSERT INTO airlock_versions (airlock_id, version, definition, built_from, built_by,"
                + " state, testers, running_since) VALUES (?, ?, ?::jsonb, ?, ?, ?, ?::jsonb,"
                + " now())")
        .params(
            airlock,
            version,
            DEFINITION,
            from,
            by,
            state,
            List.of("draft", "awaiting_approval", "stopped").contains(state)
                ? "[\"" + by + "\"]"
                : null)
        .update();
  }

  /** The state written by SQL, where a test needs no step to have taken it there. */
  public void setState(String airlock, String version, String state) {
    assertThat(
            db.get()
                .sql("UPDATE airlock_versions SET state = ? WHERE airlock_id = ? AND version = ?")
                .params(state, airlock, version)
                .update())
        .isEqualTo(1);
  }

  /** What a deploy of the opened version leaves on a version that no longer fits it. */
  public void setInvalid(String airlock, String version, String reason) {
    assertThat(
            db.get()
                .sql(
                    "UPDATE airlock_versions SET invalid_reason = ? WHERE airlock_id = ? AND"
                        + " version = ?")
                .params(reason, airlock, version)
                .update())
        .isEqualTo(1);
  }

  /**
   * One exchange of a version of the airlock in build-lab, as its pod sends the line, sealed: eric
   * asked, and the verifiers gave their verdicts on the answer. The readable fields are the test's,
   * the sealed text the shared vectors' exchange ({@link SealedLines}), which the backend never
   * opens.
   *
   * @param outcome {@code answered}, {@code dont_know}, {@code refused} or {@code error}
   * @param verdicts {@code PASS}, {@code WARN} or {@code FAIL}, one per verifier that ran
   */
  public static String exchange(
      String airlock, String version, Instant ts, String outcome, String... verdicts) {
    return SealedLines.sealed(
        "exchange",
        Map.of(
            "ts",
            ts.toString(),
            "trace_id",
            UUID.randomUUID().toString(),
            "space",
            SPACE_ID,
            "airlock",
            airlock,
            "version",
            version,
            "user",
            ASKER,
            "outcome",
            outcome,
            "verifiers",
            Stream.of(verdicts).map(verdict -> new Verifier("figures", verdict)).toList()));
  }

  /** A verifier's entry on an exchange's line, in the order a pod writes its fields. */
  private record Verifier(String name, String verdict) {}

  /**
   * One call of a tool of a version of the airlock in build-lab through its door, as its pod sends
   * the line, sealed: eric's agent called it, no question asked. The readable fields are the
   * test's, the sealed arguments the shared vectors' {@code tool-call} ({@link SealedLines}).
   */
  public static String toolCall(String airlock, String version, Instant ts) {
    return SealedLines.sealed(
        "tool-call",
        Map.of(
            "ts",
            ts.toString(),
            "trace_id",
            UUID.randomUUID().toString(),
            "space",
            SPACE_ID,
            "airlock",
            airlock,
            "version",
            version,
            "user",
            ASKER));
  }

  /**
   * A request the version's pod refused, its asker on no tester list of it: no exchange. Sealed as
   * every refusal is, the shared vectors' refusal with this version's readable fields.
   */
  public static String refusal(String airlock, String version, Instant ts) {
    return SealedLines.sealed(
        "refusal",
        Map.of(
            "ts",
            ts.toString(),
            "trace_id",
            UUID.randomUUID().toString(),
            "space",
            SPACE_ID,
            "airlock",
            airlock,
            "version",
            version,
            "user",
            "leo@example.com",
            "reason",
            "tester"));
  }

  /**
   * The line handed over on the ingest port with the ingest token of the version it names, as its
   * pod hands it over; it must be taken.
   */
  public static void ingested(int ingestPort, String line) {
    JsonNode named = JSON.readTree(line);
    String token =
        AuditIngestToken.of(
            BackendTestConfig.INGEST_KEY,
            named.path("space").asString(),
            named.path("airlock").asString(),
            named.path("version").asString());
    HttpResponse<String> response =
        send(
            HttpRequest.newBuilder(
                    URI.create("http://localhost:" + ingestPort + "/v1/audit/events"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(line)),
            token);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
  }

  /** Returns once that many sessions of the class's database wait for a row another one holds. */
  public void awaitWaitingForARow(int sessions) {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
    int waiting;
    do {
      waiting =
          db.get()
              .sql(
                  "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND"
                      + " wait_event_type = 'Lock'")
              .query(Integer.class)
              .single();
      if (waiting != sessions) {
        try {
          Thread.sleep(20);
        } catch (InterruptedException interrupted) {
          Thread.currentThread().interrupt();
          throw new IllegalStateException(interrupted);
        }
      }
    } while (waiting != sessions && Instant.now().isBefore(deadline));
    assertThat(waiting).as("sessions waiting for a row").isEqualTo(sessions);
  }

  /** An airlock id no other test uses. */
  public static String unique() {
    return "hr-" + UUID.randomUUID().toString().substring(0, 8);
  }

  public void created(String bearer, String path, String body) {
    HttpResponse<String> response =
        send(
            HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)),
            bearer);
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
  }

  public HttpResponse<String> post(String bearer, String path, String body) {
    return send(
        HttpRequest.newBuilder(uri(path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)),
        bearer);
  }

  public HttpResponse<String> put(String bearer, String path, String body) {
    return send(
        HttpRequest.newBuilder(uri(path))
            .header("Content-Type", "application/json")
            .PUT(HttpRequest.BodyPublishers.ofString(body)),
        bearer);
  }

  public static Stream<String> errors(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("errors").valueStream().map(JsonNode::asString);
  }

  public static String detail(HttpResponse<String> response) {
    return JSON.readTree(response.body()).path("detail").asString();
  }

  public HttpResponse<String> get(String bearer, String path) {
    return send(HttpRequest.newBuilder(uri(path)).GET(), bearer);
  }

  public URI uri(String path) {
    return URI.create("http://localhost:" + port.getAsInt() + path);
  }

  public static HttpResponse<String> send(HttpRequest.Builder request, String bearer) {
    return Http.send(Http.bearer(request, bearer).build());
  }
}
