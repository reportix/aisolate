package com.reportix.aisolate.backend.application;

import static com.reportix.aisolate.backend.application.ConversationPod.JSON;
import static com.reportix.aisolate.backend.application.ConversationPod.ingestToken;
import static com.reportix.aisolate.backend.application.ConversationPod.openBody;
import static com.reportix.aisolate.backend.application.ConversationPod.subject;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import com.reportix.aisolate.identity.testing.Http;
import com.reportix.aisolate.identity.testing.Tokens;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;

/**
 * An admin erases a person's conversations on the API ({@code DELETE /v1/conversations}), without
 * reading them: everywhere, or in a space, an airlock or both. The answer counts what went, and one
 * row of {@code conversation_events} records who, when, whose, where and how many, never text, also
 * when nothing went. The person's memory key stays. Who else may not is {@link
 * AccessIntegrationTest}'s.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=conversation_erasure")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
class ConversationErasureIntegrationTest {

  private static final Instant AT = Instant.parse("2026-12-03T10:15:30.123Z");
  private static final String QUESTION = "What is my notice period? ZXQJ-7731";

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;

  private final String admin = Tokens.forOperator("andrew", "password");
  private final String eric = Tokens.forUser("eric", "password");
  private final String ivy = Tokens.forUser("ivy", "password");

  /** Each test's own: an airlock's id is the install's, whatever its space. */
  private final String suffix = UUID.randomUUID().toString().substring(0, 8);

  private final String first = "first-" + suffix;
  private final String second = "second-" + suffix;
  private final String third = "third-" + suffix;

  private ConversationPod pod;

  /** Two airlocks that keep conversations. */
  private String space;

  /** One more, of a third airlock. */
  private String otherSpace;

  /** The last row of {@code conversation_events} before the test: the table keeps every row. */
  private long eventsBefore;

  @BeforeEach
  void twoSpacesAndNoConversation() {
    // The database is the class's own: a person's counts are this test's alone.
    db.sql("DELETE FROM conversations").update();
    eventsBefore =
        db.sql("SELECT coalesce(max(id), 0) FROM conversation_events").query(Long.class).single();
    pod = new ConversationPod(port, auditIngestConnector.getLocalPort());
    space = pod.space(admin, Map.of(first, true, second, true));
    otherSpace = pod.space(admin, Map.of(third, true));
  }

  @Test
  void givenAnAdmin_whenAPersonsConversationsAreErased_thenTheCountsAndTheRecord() {
    // Arrange: two conversations of eric's, of three exchanges and one, and one of ivy's
    store(eric, space, first, "conversation-1", 3);
    store(eric, otherSpace, third, "conversation-2", 1);
    store(ivy, space, first, "conversation-1", 2);

    // Act
    HttpResponse<String> response = erase("subject=" + encoded(subject(eric)));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(JSON.readTree("{\"conversations\":2,\"exchanges\":4}"));
    assertThat(conversationsOf(eric)).isZero();
    assertThat(conversationsOf(ivy)).isEqualTo(1);
    assertThat(exchangesOf(ivy)).isEqualTo(2);
    assertThat(events())
        .singleElement()
        .isEqualTo(
            Map.of(
                "actor", "andrew",
                "action", "erased",
                "subject", subject(eric),
                "space", "null",
                "airlock", "null",
                "conversations", "2",
                "exchanges", "4"));
  }

  @ParameterizedTest
  @MethodSource("narrowings")
  void givenASpaceOrAnAirlock_whenErased_thenOnlyThere(
      String spaceGiven, String airlockGiven, List<String> gone) {
    // Arrange: one conversation of eric's in each of the three airlocks, and ivy's in the first
    store(eric, space, first, "conversation-1", 2);
    store(eric, space, second, "conversation-1", 1);
    store(eric, otherSpace, third, "conversation-1", 1);
    store(ivy, space, first, "conversation-1", 1);
    String spaceId = idOf(spaceGiven);
    String airlockId = idOf(airlockGiven);
    String query =
        "subject="
            + encoded(subject(eric))
            + (spaceId == null ? "" : "&space=" + spaceId)
            + (airlockId == null ? "" : "&airlock=" + airlockId);

    // Act
    HttpResponse<String> response = erase(query);

    // Assert: the person's conversations elsewhere, and the other person's there, stay
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    List<String> erased = gone.stream().map(this::idOf).toList();
    assertThat(placesOf(eric))
        .containsExactlyInAnyOrderElementsOf(
            Stream.of(first, second, third).filter(a -> !erased.contains(a)).toList());
    assertThat(placesOf(ivy)).containsExactly(first);
    assertThat(events())
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("space")).isEqualTo(String.valueOf(spaceId));
          assertThat(row.get("airlock")).isEqualTo(String.valueOf(airlockId));
          assertThat(row.get("conversations")).isEqualTo(String.valueOf(gone.size()));
        });
  }

  /**
   * Each narrows: the space to its airlocks, the airlock to itself. Airlocks are named by role: the
   * test's first and second of its space, its third of the other space.
   */
  static Stream<Arguments> narrowings() {
    return Stream.of(
        arguments(named("a space and an airlock", "space"), "first", List.of("first")),
        arguments(named("a space", "space"), null, List.of("first", "second")),
        arguments(named("an airlock", null), "second", List.of("second")));
  }

  @Test
  void givenNothingToErase_whenErased_thenZerosAndStillARecord() {
    // Arrange: a person with no conversation, and eric with one, which stays
    store(eric, space, first, "conversation-1", 1);

    // Act
    HttpResponse<String> response = erase("subject=" + encoded(subject(ivy)));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(JSON.readTree("{\"conversations\":0,\"exchanges\":0}"));
    assertThat(events())
        .singleElement()
        .satisfies(row -> {
          assertThat(row.get("subject")).isEqualTo(subject(ivy));
          assertThat(row.get("conversations")).isEqualTo("0");
          assertThat(row.get("exchanges")).isEqualTo("0");
        });
    assertThat(conversationsOf(eric)).isEqualTo(1);
  }

  @ParameterizedTest
  @MethodSource("noSubject")
  void givenNoSubject_whenErased_then400AndNoRecord(String query) {
    // Arrange
    store(eric, space, first, "conversation-1", 1);

    // Act
    HttpResponse<String> response = erase(query);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(events()).isEmpty();
    assertThat(conversationsOf(eric)).isEqualTo(1);
  }

  /** Absent, empty and blank. */
  static Stream<Arguments> noSubject() {
    return Stream.of(
        arguments(named("absent", "")),
        arguments(named("absent, with a space", "space=hr-space")),
        arguments(named("empty", "subject=")),
        arguments(named("blank", "subject=%20%20")));
  }

  @ParameterizedTest
  @MethodSource("subjectsNoKeyCanBeFor")
  void givenASubjectNoKeyCanBeFor_whenErased_then400NamingTheSubjectAndNoRecord(String subject) {
    // Arrange
    store(eric, space, first, "conversation-1", 1);

    // Act
    HttpResponse<String> response = erase("subject=" + subject);

    // Assert: refused as a person whose conversations cannot exist, before anything is removed
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString()).isEqualTo("subject");
    assertThat(events()).isEmpty();
    assertThat(conversationsOf(eric)).isEqualTo(1);
  }

  /**
   * The query's text, percent-encoded. No lone surrogate: no UTF-8 holds one, and Tomcat refuses
   * the bytes that would ({@code %ED%A0%80}) and drops the parameter, which is then missing.
   */
  static Stream<Arguments> subjectsNoKeyCanBeFor() {
    return Stream.of(
        arguments(named("1,025 bytes", encoded("é".repeat(512) + "a"))),
        arguments(named("U+0000", "a%00b")));
  }

  @ParameterizedTest
  @MethodSource("placesThatCannotBe")
  void givenAPlaceNoSpaceOrAirlockCanHave_whenErased_then400AndNoRecord(
      String parameter, String value) {
    // Arrange: a blank one would otherwise be recorded as where an erasure was
    store(eric, space, first, "conversation-1", 1);

    // Act
    HttpResponse<String> response =
        erase("subject=" + encoded(subject(eric)) + "&" + parameter + "=" + encoded(value));

    // Assert: the parameter named, and nothing gone
    assertThat(response.statusCode()).as(response.body()).isEqualTo(400);
    assertThat(JSON.readTree(response.body()).path("detail").asString()).isEqualTo(parameter);
    assertThat(events()).isEmpty();
    assertThat(conversationsOf(eric)).isEqualTo(1);
  }

  static Stream<Arguments> placesThatCannotBe() {
    return Stream.of(
        arguments("space", ""),
        arguments("space", " "),
        arguments("airlock", ""),
        arguments("airlock", "Hr Contracts"));
  }

  @Test
  void givenAnErasure_whenRecorded_thenTheRowHoldsNoText() {
    // Arrange: conversations that held the marker, in clear only between the pod and the backend
    store(eric, space, first, "conversation-1", QUESTION);
    store(eric, space, second, "conversation-1", QUESTION);

    // Act
    HttpResponse<String> response = erase("subject=" + encoded(subject(eric)));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(response.body()).doesNotContain("ZXQJ-7731");
    List<String> rows =
        db.sql("SELECT row_to_json(e)::text FROM conversation_events e WHERE id > ?")
            .param(eventsBefore)
            .query(String.class)
            .list();
    assertThat(rows).singleElement().asString().doesNotContain("ZXQJ-7731", "notice period");
  }

  @Test
  void givenAnErasure_whenDone_thenThePersonsMemoryKeyStays() {
    // Arrange: the first open made it
    store(eric, space, first, "conversation-1", 1);
    String key = memoryKeyOf(eric);
    assertThat(key).isNotNull();

    // Act
    HttpResponse<String> response = erase("subject=" + encoded(subject(eric)));

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(conversationsOf(eric)).isZero();
    assertThat(memoryKeyOf(eric)).isEqualTo(key);
  }

  @Test
  void givenTheIngestPort_whenTheErasureIsAsked_then404() {
    // Arrange: an admin's token, which the ingest port never reads
    store(eric, space, first, "conversation-1", 1);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:"
                        + auditIngestConnector.getLocalPort()
                        + "/v1/conversations?subject="
                        + encoded(subject(eric))))
            .DELETE();

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, admin).build());

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
    assertThat(conversationsOf(eric)).isEqualTo(1);
    assertThat(events()).isEmpty();
  }

  // Helpers

  /** As many exchanges in one conversation, stored as a pod stores them. */
  private void store(String person, String inSpace, String airlock, String id, int exchanges) {
    for (int i = 1; i <= exchanges; i++) {
      pod.store(
          ingestToken(inSpace, airlock, "v1"),
          person,
          openBody(inSpace, airlock, "v1", id),
          AT.plusSeconds(i),
          "question " + i);
    }
  }

  private void store(String person, String inSpace, String airlock, String id, String question) {
    pod.store(
        ingestToken(inSpace, airlock, "v1"),
        person,
        openBody(inSpace, airlock, "v1", id),
        AT,
        question);
  }

  /** {@code DELETE /v1/conversations} on the API port, as the admin. */
  private HttpResponse<String> erase(String query) {
    return pod.api("DELETE", admin, "/v1/conversations?" + query, null);
  }

  /** The test's id for a role a narrowing names: its space, or one of its three airlocks. */
  private String idOf(String role) {
    return role == null
        ? null
        : switch (role) {
          case "space" -> space;
          case "first" -> first;
          case "second" -> second;
          case "third" -> third;
          default -> throw new IllegalArgumentException(role);
        };
  }

  private static String encoded(String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private long conversationsOf(String person) {
    return db.sql("SELECT count(*) FROM conversations WHERE subject = ?")
        .param(subject(person))
        .query(Long.class)
        .single();
  }

  private long exchangesOf(String person) {
    return db.sql(
            "SELECT count(*) FROM conversation_exchanges e JOIN conversations c"
                + " ON c.id = e.conversation WHERE c.subject = ?")
        .param(subject(person))
        .query(Long.class)
        .single();
  }

  /** The airlocks the person has conversations in. */
  private List<String> placesOf(String person) {
    return db.sql("SELECT airlock FROM conversations WHERE subject = ?")
        .param(subject(person))
        .query(String.class)
        .list();
  }

  /** The rows this test recorded, each column as text, a NULL as {@code null}. */
  private List<Map<String, String>> events() {
    return db.sql(
            "SELECT actor, action, subject, space, airlock, conversations, exchanges"
                + " FROM conversation_events WHERE id > ? ORDER BY id")
        .param(eventsBefore)
        .query((rs, n) ->
            Map.of(
                "actor", rs.getString("actor"),
                "action", rs.getString("action"),
                "subject", rs.getString("subject"),
                "space", String.valueOf(rs.getString("space")),
                "airlock", String.valueOf(rs.getString("airlock")),
                "conversations", rs.getString("conversations"),
                "exchanges", rs.getString("exchanges")))
        .list();
  }

  /** The person's memory key's row, as PostgreSQL writes it as JSON. */
  private String memoryKeyOf(String person) {
    return db.sql(
            "SELECT row_to_json(k)::text FROM person_keys k WHERE subject = ? AND purpose ="
                + " 'memory'")
        .param(subject(person))
        .query(String.class)
        .optional()
        .orElse(null);
  }
}
