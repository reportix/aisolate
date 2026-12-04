package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository;
import com.reportix.aisolate.backend.domain.conversation.ConversationRepository.Slot;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.support.TransactionOperations;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Who may call what, GitLab's group model: andrew is the admin; in roles-lab jasmine is a
 * developer; in roles-other jasmine is only a user; the auditor reads the audit and develops none;
 * the approver decides requests to read a person's audit text and reads no audit line;
 * auditor-approver holds both of those roles; guest has no role, develops none and is a builder of
 * roles-lab, which opens the building endpoints to them and nothing else. Bodies are empty, so an
 * allowed call fails its own checks (400, 404) and changes nothing: only the guard's 403 counts.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class)
@ContextConfiguration(initializers = BackendTestConfig.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccessIntegrationTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final Map<String, String> TOKENS = new ConcurrentHashMap<>();

  /** Who asks airlocks, signed in at the users' identity provider: a draft's testers among them. */
  private static final Set<String> PEOPLE = Set.of("eric");

  /** An airlock of each space, whose conversations are counted: a count needs one that exists. */
  private static final Map<String, String> COUNTED =
      Map.of("roles-lab", "roles-lab-counted", "roles-other", "roles-other-counted");

  @LocalServerPort int port;
  @Autowired ConversationRepository conversations;
  @Autowired TransactionOperations transactions;
  @Autowired JdbcClient db;

  @BeforeAll
  void createSpaces() {
    for (String space :
        new String[] {
          """
          {"id":"roles-lab","name":"Roles lab","description":"Where roles are tried.",
           "developers":["jasmine@example.com"],"builders":["guest@example.com"],
           "roles":["employee"]}
          """,
          """
          {"id":"roles-other","name":"Roles other","roles":["employee"]}
          """
        }) {
      assertThat(send("andrew", "POST", "/v1/spaces", space).statusCode()).isIn(201, 409);
    }
    COUNTED.forEach((space, airlock) ->
        assertThat(
                send(
                        "andrew",
                        "POST",
                        "/v1/spaces/" + space + "/airlocks",
                        "{\"id\":\"%s\",\"name\":\"%s\",\"conversations\":{\"keep\":true}}"
                            .formatted(airlock, airlock))
                    .statusCode())
            .isIn(201, 409));
  }

  @ParameterizedTest(name = "{0} {1} {2}: allowed {3}")
  @CsvSource({
    // Spaces: the list holds what one may open; a space's own parts are the admin's
    "auditor,    GET,    /v1/spaces,                          true",
    "andrew, GET,    /v1/spaces/roles-lab,                true",
    "jasmine,    GET,    /v1/spaces/roles-lab,                true",
    "auditor,    GET,    /v1/spaces/roles-lab,                false",
    "jasmine,    GET,    /v1/spaces/roles-other,              false",
    "andrew, POST,   /v1/spaces,                          true",
    "jasmine,    POST,   /v1/spaces,                          false",
    "andrew, PUT,    /v1/spaces/roles-lab,                true",
    "jasmine,    PUT,    /v1/spaces/roles-lab,                false",
    "jasmine,    DELETE, /v1/spaces,                          false",
    // Airlocks and deploys: the space's developers and the admin
    "andrew, POST,   /v1/spaces/roles-lab/airlocks,       true",
    "jasmine,    POST,   /v1/spaces/roles-lab/airlocks,       true",
    "auditor,    POST,   /v1/spaces/roles-lab/airlocks,       false",
    "jasmine,    POST,   /v1/spaces/roles-other/airlocks,     false",
    "jasmine,    GET,    /v1/spaces/roles-other/airlocks,     false",
    "jasmine,    PUT,    /v1/spaces/roles-other/airlocks/x,   false",
    "jasmine,    DEPLOY, /v1/spaces/roles-lab/deploy,         true",
    "auditor,    DEPLOY, /v1/spaces/roles-lab/deploy,         false",
    "jasmine,    DEPLOY, /v1/spaces/roles-other/deploy,       false",
    // The audit: the admin and the auditor all, a developer their own spaces
    "auditor,    GET,    /v1/audit/events,                    true",
    "jasmine,    GET,    /v1/audit/events?space=roles-lab,    true",
    "jasmine,    GET,    /v1/audit/events?space=roles-other,  false",
    // Credentials: the admin reveals, after a fresh sign-in
    "andrew,     POST,   /v1/credentials/x/reveal,            true",
    "jasmine,    POST,   /v1/credentials/x/reveal,            false",
    "auditor,    POST,   /v1/credentials/x/reveal,            false",
    // A builder: the spaces they build in, and nothing a developer, the auditor or the admin
    // reaches, of the space they build in least of all
    "guest,      GET,    /v1/build/spaces,                    true",
    "guest,      GET,    /v1/spaces/roles-lab,                false",
    "guest,      GET,    /v1/spaces/roles-lab/airlocks,       false",
    "guest,      POST,   /v1/spaces/roles-lab/airlocks,       false",
    "guest,      GET,    /v1/llms,                            false",
    "guest,      GET,    /v1/data-sources,                    false",
    "guest,      GET,    /v1/audit/events,                    false",
    "guest,      GET,    /v1/audit/events?space=roles-lab,    false",
    "guest,      GET,    /v1/traces,                          false",
    "guest,      GET,    /v1/metrics,                         false",
    "guest,      GET,    /v1/monitoring,                      false",
    "guest,      POST,   /v1/credentials/any/reveal,          false",
    "guest,      PUT,    /v1/spaces/roles-lab,                false",
    "guest,      DEPLOY, /v1/spaces/roles-lab/deploy,         false",
    "guest,      PUT,    /v1/spaces/roles-lab/airlocks/a/versions/v/opened, false",
    // The versions opened for building: the space's builders, its developers and the admin
    "guest,      GET,    /v1/spaces/roles-lab/build/opened,   true",
    "guest,      GET,    /v1/spaces/roles-other/build/opened, false",
    "jasmine,    GET,    /v1/spaces/roles-lab/build/opened,   true",
    "auditor,    GET,    /v1/spaces/roles-lab/build/opened,   false",
    // Built versions, to list, build, read and save: the same three, in their space alone
    "guest,      GET,    /v1/spaces/roles-lab/build/versions, true",
    "guest,      POST,   /v1/spaces/roles-lab/build/versions, true",
    "guest,      GET,    /v1/spaces/roles-other/build/versions, false",
    "auditor,    POST,   /v1/spaces/roles-lab/build/versions, false",
    "guest,      GET,    /v1/spaces/roles-lab/build/versions/a/v, true",
    "guest,      PUT,    /v1/spaces/roles-lab/build/versions/a/v, true",
    "jasmine,    PUT,    /v1/spaces/roles-lab/build/versions/a/v, true",
    "guest,      POST,   /v1/spaces/roles-other/build/versions, false",
    "guest,      GET,    /v1/spaces/roles-other/build/versions/a/v, false",
    "guest,      PUT,    /v1/spaces/roles-other/build/versions/a/v, false",
    "jasmine,    GET,    /v1/spaces/roles-other/build/versions, false",
    "auditor,    GET,    /v1/spaces/roles-lab/build/versions, false",
    "auditor,    GET,    /v1/spaces/roles-lab/build/versions/a/v, false",
    "auditor,    PUT,    /v1/spaces/roles-lab/build/versions/a/v, false",
    // A built version's states: its builder asks, stops, restarts and withdraws; a developer of
    // the space or the admin approves and refuses, which a builder who is no developer never does
    "guest,      POST,   /v1/spaces/roles-lab/build/versions/a/v/approve, false",
    "guest,      POST,   /v1/spaces/roles-lab/build/versions/a/v/refuse, false",
    "guest,      POST,   /v1/spaces/roles-lab/build/versions/a/v/ask, true",
    "guest,      POST,   /v1/spaces/roles-lab/build/versions/a/v/stop, true",
    "guest,      POST,   /v1/spaces/roles-lab/build/versions/a/v/restart, true",
    "guest,      POST,   /v1/spaces/roles-lab/build/versions/a/v/withdraw, true",
    "jasmine,    POST,   /v1/spaces/roles-lab/build/versions/a/v/approve, true",
    "jasmine,    POST,   /v1/spaces/roles-lab/build/versions/a/v/refuse, true",
    "auditor,    POST,   /v1/spaces/roles-lab/build/versions/a/v/ask, false",
    "guest,      POST,   /v1/spaces/roles-other/build/versions/a/v/withdraw, false",
    // The record of the space's versions: those who build in it, and the auditor; the counts of
    // a built version's exchanges: those who build in it alone
    "guest,      GET,    /v1/spaces/roles-lab/build/events,   true",
    "auditor,    GET,    /v1/spaces/roles-lab/build/events,   true",
    "auditor,    GET,    /v1/spaces/roles-lab/build/versions/a/v/counts, false",
    "jasmine,    GET,    /v1/spaces/roles-other/build/events, false",
    // Openings of a person's audit text: the auditor requests, and a space's developer, for
    // that space (an empty body is refused 400 then); the auditor, the approver and the admin read
    // every opening and the record; a developer her own alone, so every opening and the whole
    // record are refused her, and an id that is none is 404 to her; a builder none of it
    "auditor,    POST,   /v1/audit/openings,                  true",
    "approver,   POST,   /v1/audit/openings,                  false",
    "andrew,     POST,   /v1/audit/openings,                  false",
    "jasmine,    POST,   /v1/audit/openings,                  true",
    "guest,      POST,   /v1/audit/openings,                  false",
    "auditor,    GET,    /v1/audit/openings,                  true",
    "approver,   GET,    /v1/audit/openings,                  true",
    "andrew,     GET,    /v1/audit/openings,                  true",
    "jasmine,    GET,    /v1/audit/openings,                  false",
    "jasmine,    GET,    /v1/audit/openings?view=mine,        true",
    "guest,      GET,    /v1/audit/openings,                  false",
    "guest,      GET,    /v1/audit/openings?view=mine,        false",
    "auditor,    GET,    /v1/audit/openings/999999999,        true",
    "approver,   GET,    /v1/audit/openings/999999999,        true",
    "andrew,     GET,    /v1/audit/openings/999999999,        true",
    "jasmine,    GET,    /v1/audit/openings/999999999,        true",
    "guest,      GET,    /v1/audit/openings/999999999,        false",
    "auditor,    GET,    /v1/audit/openings/events,           true",
    "approver,   GET,    /v1/audit/openings/events,           true",
    "andrew,     GET,    /v1/audit/openings/events,           true",
    "jasmine,    GET,    /v1/audit/openings/events,           false",
    "guest,      GET,    /v1/audit/openings/events,           false",
    "auditor,    GET,    /v1/audit/openings/verify,           true",
    "approver,   GET,    /v1/audit/openings/verify,           true",
    "andrew,     GET,    /v1/audit/openings/verify,           true",
    "jasmine,    GET,    /v1/audit/openings/verify,           false",
    "guest,      GET,    /v1/audit/openings/verify,           false",
    // Deciding a request is the approver's, whoever else they are, and never the admin's;
    // withdrawing and closing are a requester's, the auditor's or a developer's (an id that is
    // none is 404 to them)
    "approver,   POST,   /v1/audit/openings/999999999/approve,  true",
    "auditor-approver, POST, /v1/audit/openings/999999999/approve, true",
    "auditor,    POST,   /v1/audit/openings/999999999/approve,  false",
    "andrew,     POST,   /v1/audit/openings/999999999/approve,  false",
    "jasmine,    POST,   /v1/audit/openings/999999999/approve,  false",
    "guest,      POST,   /v1/audit/openings/999999999/approve,  false",
    "approver,   POST,   /v1/audit/openings/999999999/deny,     true",
    "auditor-approver, POST, /v1/audit/openings/999999999/deny, true",
    "auditor,    POST,   /v1/audit/openings/999999999/deny,     false",
    "andrew,     POST,   /v1/audit/openings/999999999/deny,     false",
    "jasmine,    POST,   /v1/audit/openings/999999999/deny,     false",
    "guest,      POST,   /v1/audit/openings/999999999/deny,     false",
    "auditor,    POST,   /v1/audit/openings/999999999/withdraw, true",
    "approver,   POST,   /v1/audit/openings/999999999/withdraw, false",
    "andrew,     POST,   /v1/audit/openings/999999999/withdraw, false",
    "jasmine,    POST,   /v1/audit/openings/999999999/withdraw, true",
    "guest,      POST,   /v1/audit/openings/999999999/withdraw, false",
    "auditor,    POST,   /v1/audit/openings/999999999/close,    true",
    "approver,   POST,   /v1/audit/openings/999999999/close,    false",
    "andrew,     POST,   /v1/audit/openings/999999999/close,    false",
    "jasmine,    POST,   /v1/audit/openings/999999999/close,    true",
    "guest,      POST,   /v1/audit/openings/999999999/close,    false",
    // A person's conversations erased: the admin's alone, so neither a developer, a builder nor
    // the auditor. A blank subject, which the admin's call is then refused for (400)
    "andrew,     DELETE, /v1/conversations?subject=%20,       true",
    "jasmine,    DELETE, /v1/conversations?subject=%20,       false",
    "guest,      DELETE, /v1/conversations?subject=%20,       false",
    "auditor,    DELETE, /v1/conversations?subject=%20,       false"
  })
  void givenCallerRole_whenEndpointCalled_thenAllowedOrForbidden(
      String caller, String method, String path, boolean allowed) {
    // Arrange: an empty body, or for a deploy an empty multipart
    String body = "{}";

    // Act
    HttpResponse<String> response = send(caller, method, path, body);

    // Assert
    assertThat(response.statusCode() != 403)
        .as("%s %s %s: %s %s", caller, method, path, response.statusCode(), response.body())
        .isEqualTo(allowed);
  }

  @ParameterizedTest(name = "{0} {1} {2}: allowed {3}")
  @CsvSource({
    // The install's LLMs and data sources: every developer reads them, the admin alone writes
    "andrew,    GET,    '',     true",
    "andrew,    GET,    /x,     true",
    "andrew,    POST,   '',     true",
    "andrew,    PUT,    /x,     true",
    "andrew,    DELETE, /x,     true",
    "jasmine,   GET,    '',     true",
    "jasmine,   GET,    /x,     true",
    "jasmine,   POST,   '',     false",
    "jasmine,   PUT,    /x,     false",
    "jasmine,   DELETE, /x,     false",
    // The auditor develops no space
    "auditor,   GET,    '',     false",
    "auditor,   GET,    /x,     false",
    "auditor,   POST,   '',     false",
    "auditor,   PUT,    /x,     false",
    "auditor,   DELETE, /x,     false",
    "anonymous, GET,    '',     false",
    "anonymous, GET,    /x,     false",
    "anonymous, POST,   '',     false",
    "anonymous, PUT,    /x,     false",
    "anonymous, DELETE, /x,     false"
  })
  void givenCallerRole_whenGlobalLlmOrDataSourceEndpointCalled_thenAllowedOrRefused(
      String caller, String method, String id, boolean allowed) {
    // Arrange: x exists in neither list, so an allowed call ends in 400 or 404
    List<String> paths = List.of("/v1/llms" + id, "/v1/data-sources" + id);

    // Act
    List<Integer> statuses =
        paths.stream().map(path -> send(caller, method, path, "{}").statusCode()).toList();

    // Assert
    assertThat(statuses)
        .as("%s %s %s: %s", caller, method, paths, statuses)
        .allMatch(status -> (status != 401 && status != 403) == allowed);
  }

  @ParameterizedTest(name = "{0}: {1}")
  @CsvSource({
    // jasmine develops roles-lab, where the conversation is, and guest builds there: the erasure
    // is the admin's alone. eric, a draft's tester as anyone who asks airlocks, holds a person's
    // token from the users' identity provider, which the API does not take
    "jasmine,   403",
    "auditor,   403",
    "guest,     403",
    "eric,      401",
    "anonymous, 401"
  })
  void givenNoAdmin_whenAPersonsConversationsAreErased_thenRefusedAndNothingGoes(
      String caller, int status) {
    // Arrange: a person's conversation of two exchanges in roles-lab
    String subject = "s-" + UUID.randomUUID();
    for (int i = 0; i < 2; i++) {
      transactions.executeWithoutResult(s -> {
        Slot slot =
            conversations.take("roles-lab", "roles-assistant", subject, "default", "pk_test");
        conversations.insert(
            slot, Instant.now(), "v1", null, UUID.randomUUID().toString(), new byte[29], null);
      });
    }

    // Act
    HttpResponse<String> response =
        send(caller, "DELETE", "/v1/conversations?subject=" + subject + "&space=roles-lab", "");

    // Assert: nothing removed and nothing recorded
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
    assertThat(
            db.sql(
                    "SELECT count(*) FROM conversation_exchanges e JOIN conversations c"
                        + " ON c.id = e.conversation WHERE c.subject = ?")
                .param(subject)
                .query(Long.class)
                .single())
        .isEqualTo(2);
    assertThat(
            db.sql("SELECT count(*) FROM conversation_events WHERE subject = ?")
                .param(subject)
                .query(Long.class)
                .single())
        .isZero();
  }

  @ParameterizedTest(name = "{0} in {1}: {2}")
  @CsvSource({
    // The admin, and the developers of the airlock's space
    "andrew,    roles-lab,   200",
    "jasmine,   roles-lab,   200",
    // jasmine develops roles-lab alone: another space's developer
    "jasmine,   roles-other, 403",
    // guest builds in roles-lab, which opens no count, and is nothing in roles-other
    "guest,     roles-lab,   403",
    "guest,     roles-other, 403",
    "auditor,   roles-lab,   403",
    // eric holds a person's token from the users' identity provider, which the API does not take
    "eric,      roles-lab,   401",
    "anonymous, roles-lab,   401"
  })
  void givenCaller_whenAnAirlocksConversationsAreCounted_thenAllowedOrRefused(
      String caller, String space, int status) {
    // Arrange: an airlock that exists, so that the admin and its developers are answered
    String path =
        "/v1/spaces/" + space + "/airlocks/" + COUNTED.get(space) + "/conversations/stats";

    // Act
    HttpResponse<String> response = send(caller, "GET", path, "");

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
  }

  @Test
  void givenUserOfTheSpace_whenDeploy_then403SayingWhomToAsk() {
    // Arrange: jasmine only asks roles-other's airlocks

    // Act
    HttpResponse<String> response = send("jasmine", "DEPLOY", "/v1/spaces/roles-other/deploy", "");

    // Assert
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo(
            "You are not a developer of space roles-other: ask its admin to add you as Developer.");
  }

  // The refusal through the route, end to end: the check throws it, and the answer says it. A space
  // that does not exist is refused in the same words, so the answer tells nobody which spaces do.
  @ParameterizedTest(name = "{0} in {1}")
  @CsvSource({"auditor, roles-lab", "auditor, roles-nowhere", "guest, roles-nowhere"})
  void givenNoRoleInTheSpaceOrNoSuchSpace_whenOpenedAreListed_then403SayingWhomToAsk(
      String caller, String space) {
    // Arrange: the auditor is nothing in roles-lab; guest builds there and nowhere else

    // Act
    HttpResponse<String> response =
        send(caller, "GET", "/v1/spaces/" + space + "/build/opened", "");

    // Assert
    assertThat(response.statusCode()).isEqualTo(403);
    assertThat(JSON.readTree(response.body()).path("detail").asString())
        .isEqualTo(
            "You are not a builder of space " + space + ": ask its admin to add you as Builder.");
  }

  // The spaces' own list carries each space's developers, models and data sources: a builder is
  // shown none of it, so the list stays empty for them.
  @Test
  void givenABuilderOnly_whenSpacesAreListed_thenNone() {
    // Arrange: guest builds in roles-lab and develops no space

    // Act
    HttpResponse<String> response = send("guest", "GET", "/v1/spaces", "");

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(JSON.readTree(response.body())).isEqualTo(JSON.createArrayNode());
  }

  @Test
  void givenABuilderOnly_whenBuildSpacesAreListed_thenIdNameDescriptionAndRoleAlone() {
    // Arrange: guest builds in roles-lab, where jasmine develops and employees ask

    // Act
    HttpResponse<String> response = send("guest", "GET", "/v1/build/spaces", "");

    // Assert: roles-lab by its four fields and no other, so no developer, role, model or data
    // source of it; roles-other, where guest builds nothing, not at all
    assertThat(response.statusCode()).isEqualTo(200);
    List<JsonNode> spaces = JSON.readTree(response.body()).valueStream().toList();
    assertThat(spaces)
        .contains(
            JSON.readTree(
                """
                {"id":"roles-lab","name":"Roles lab","description":"Where roles are tried.",
                 "caller_role":"builder"}
                """));
    assertThat(spaces)
        .allSatisfy(space ->
            assertThat(space.propertyNames())
                .containsExactlyInAnyOrder("id", "name", "description", "caller_role"));
    assertThat(spaces)
        .extracting(space -> space.path("id").asString())
        .doesNotContain("roles-other");
  }

  @ParameterizedTest(name = "{0}: roles-lab as {1}, roles-other as {2}")
  @CsvSource(
      nullValues = "-",
      value = {
        "andrew,  admin,     admin",
        "jasmine, developer, -",
        "guest,   builder,   -",
        "auditor, -,         -"
      })
  void givenCaller_whenBuildSpacesAreListed_thenTheSpacesTheyBuildInEachWithTheirRole(
      String caller, String inLab, String inOther) {
    // Arrange: who may build where; the auditor reads and builds nowhere
    Map<String, String> expected = new HashMap<>();
    expected.put("roles-lab", inLab);
    expected.put("roles-other", inOther);

    // Act
    HttpResponse<String> response = send(caller, "GET", "/v1/build/spaces", "");

    // Assert
    assertThat(response.statusCode()).isEqualTo(200);
    Map<String, String> roles = new HashMap<>(expected);
    roles.replaceAll((space, role) -> null);
    JSON.readTree(response.body())
        .valueStream()
        .filter(space -> roles.containsKey(space.path("id").asString()))
        .forEach(
            space -> roles.put(space.path("id").asString(), space.path("caller_role").asString()));
    assertThat(roles).isEqualTo(expected);
  }

  @Test
  void givenNoToken_whenBuildSpacesAreListed_then401() {
    // Arrange / Act
    HttpResponse<String> response = send("anonymous", "GET", "/v1/build/spaces", "");

    // Assert
    assertThat(response.statusCode()).isEqualTo(401);
  }

  /** DEPLOY is a POST of the CLI's multipart form, without its parts. */
  private HttpResponse<String> send(String caller, String method, String path, String body) {
    String token =
        caller.equals("anonymous")
            ? null
            : TOKENS.computeIfAbsent(
                caller,
                user ->
                    PEOPLE.contains(user)
                        ? Tokens.forUser(user, "password")
                        : Tokens.forOperator(user, "password"));
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + path));
    if (method.equals("DEPLOY")) {
      request = Http.multipart(request, "POST", Map.of());
    } else {
      request
          .header("Content-Type", "application/json")
          .method(
              method,
              method.equals("GET") || method.equals("DELETE")
                  ? HttpRequest.BodyPublishers.noBody()
                  : HttpRequest.BodyPublishers.ofString(body));
    }
    return Http.send(Http.bearer(request, token).build());
  }
}
