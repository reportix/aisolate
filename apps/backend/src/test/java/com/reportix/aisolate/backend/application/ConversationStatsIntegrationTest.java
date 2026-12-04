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
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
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
import tools.jackson.databind.JsonNode;

/**
 * An airlock's conversation counts on the API ({@code GET
 * /v1/spaces/{spaceId}/airlocks/{airlockId}/conversations/stats}): how many conversations, people
 * and exchanges, when the one idle the longest last had an exchange, and the days in force. Numbers
 * alone: nothing is opened, and no text, id or person is in the answer. Who may ask is {@link
 * AccessIntegrationTest}'s.
 */
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    classes = BackendApplication.class,
    properties = "aisolate.test.database=conversation_stats")
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
class ConversationStatsIntegrationTest {

  private static final Instant AT = Instant.parse("2026-12-03T10:15:30.123Z");
  private static final String QUESTION = "What is my notice period? WQBN-5528";
  private static final String ANSWER =
      "{\"answer\":\"Three months, see clause 4. TRVK-0943\",\"dont_know\":false}";

  /** What of {@link #QUESTION} and {@link #ANSWER} the counts may never carry. */
  private static final List<String> MARKERS =
      List.of("WQBN-5528", "notice period", "TRVK-0943", "Three months");

  private static final String CONVERSATION = "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10";
  private static final String OTHER = "other-conversation-7";

  @LocalServerPort int port;
  @Autowired Connector auditIngestConnector;
  @Autowired JdbcClient db;

  private final String admin = Tokens.forOperator("andrew", "password");
  private final String eric = Tokens.forUser("eric", "password");
  private final String ivy = Tokens.forUser("ivy", "password");

  /** Each test's own: an airlock's id is the install's, whatever its space. */
  private final String suffix = UUID.randomUUID().toString().substring(0, 8);

  /** The airlock counted. */
  private final String counted = "counted-" + suffix;

  /** Another airlock of the same space, whose conversations are not the counted one's. */
  private final String beside = "beside-" + suffix;

  /** An airlock of another space. */
  private final String elsewhere = "elsewhere-" + suffix;

  private ConversationPod pod;

  /** The space of {@link #counted} and {@link #beside}. */
  private String space;

  /** The space of {@link #elsewhere}. */
  private String otherSpace;

  @BeforeEach
  void twoSpaces() {
    pod = new ConversationPod(port, auditIngestConnector.getLocalPort());
    space = pod.space(admin, Map.of(counted, true, beside, true));
    otherSpace = pod.space(admin, Map.of(elsewhere, true));
  }

  @Test
  void givenConversationsOfTwoPeople_whenCounted_thenTheirNumbersAndTheOldest() {
    // Arrange: eric's two conversations, of three exchanges and one, and ivy's of two; eric's in
    // the airlock beside, idle longer than any, and ivy's in another space's
    store(eric, space, counted, CONVERSATION, 3);
    store(eric, space, counted, OTHER, 1);
    store(ivy, space, counted, CONVERSATION, 2);
    store(eric, space, beside, CONVERSATION, 4);
    store(ivy, otherSpace, elsewhere, OTHER, 5);
    // the database writes each conversation's last exchange at the append: set here, so the oldest
    // is known
    lastExchangeAt(eric, space, counted, CONVERSATION, "2026-11-22T17:03:09.512Z");
    lastExchangeAt(eric, space, counted, OTHER, "2026-11-20T08:12:44.120Z");
    lastExchangeAt(ivy, space, counted, CONVERSATION, "2026-11-25T11:45:00Z");
    lastExchangeAt(eric, space, beside, CONVERSATION, "2026-11-01T00:00:00Z");
    lastExchangeAt(ivy, otherSpace, elsewhere, OTHER, "2026-11-02T00:00:00Z");

    // Act
    HttpResponse<String> response = stats(space, counted);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                """
                {"retention_days": 30, "conversations": 3, "people": 2, "exchanges": 6,
                 "oldest": "2026-11-20T08:12:44.120Z"}
                """));
  }

  @Test
  void givenNoConversation_whenCounted_thenZerosAndNoOldest() {
    // Arrange: a conversation in the airlock beside only
    store(eric, space, beside, CONVERSATION, 1);

    // Act
    HttpResponse<String> response = stats(space, counted);

    // Assert: oldest is there, null, as the AIsolate UI reads it
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()))
        .isEqualTo(
            JSON.readTree(
                """
                {"retention_days": 30, "conversations": 0, "people": 0, "exchanges": 0,
                 "oldest": null}
                """));
  }

  @ParameterizedTest
  @MethodSource("daysInForce")
  void givenAnAirlockWithItsOwnDays_whenCounted_thenTheDaysInForce(
      boolean keep, Integer days, int inForce) {
    // Arrange: the install's days are 30, its cap 90
    saveConversations(counted, keep, days);

    // Act
    HttpResponse<String> response = stats(space, counted);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    assertThat(JSON.readTree(response.body()).path("retention_days").asInt()).isEqualTo(inForce);
  }

  /**
   * The airlock's days, else the install's, never above the cap; and for an airlock that keeps none
   * all the same, whose rows still wait for the next retention run.
   */
  static Stream<Arguments> daysInForce() {
    return Stream.of(
        arguments(named("none named: the install's", true), null, 30),
        arguments(named("fewer than the install's", true), 7, 7),
        arguments(named("above the cap", true), 365, 90),
        arguments(named("kept no more", false), 7, 7));
  }

  @Test
  void givenAnAirlockOfAnotherSpace_whenCounted_then404() {
    // Arrange: the other space's airlock holds a conversation
    store(eric, otherSpace, elsewhere, CONVERSATION, 2);

    // Act: the admin, whom no space refuses, asks for it under the first space
    HttpResponse<String> response = stats(space, elsewhere);

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
    assertThat(response.body()).doesNotContain("\"exchanges\"");
  }

  @Test
  void givenCounts_whenAnswered_thenNoTextAndNoId() {
    // Arrange: questions and answers that hold the markers, in clear only between the pod and the
    // backend, in two conversations of each of two people
    for (String person : List.of(eric, ivy)) {
      for (String id : List.of(CONVERSATION, OTHER)) {
        pod.store(
            ingestToken(space, counted, "v1"),
            person,
            openBody(space, counted, "v1", id),
            AT,
            QUESTION,
            ANSWER);
      }
    }

    // Act
    HttpResponse<String> response = stats(space, counted);

    // Assert: the five numbers and nothing else
    assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
    JsonNode counts = JSON.readTree(response.body());
    assertThat(counts.propertyNames())
        .containsExactly("retention_days", "conversations", "people", "exchanges", "oldest");
    assertThat(counts.path("conversations").asInt()).isEqualTo(4);
    assertThat(response.body())
        .doesNotContain(MARKERS)
        .doesNotContain(CONVERSATION, OTHER)
        .doesNotContain(subject(eric), subject(ivy));
  }

  @Test
  void givenTheIngestPort_whenTheCountsAreAsked_then404() {
    // Arrange: an admin's token, which the ingest port never reads
    store(eric, space, counted, CONVERSATION, 1);
    HttpRequest.Builder request =
        HttpRequest.newBuilder(
                URI.create(
                    "http://localhost:"
                        + auditIngestConnector.getLocalPort()
                        + path(space, counted)))
            .GET();

    // Act
    HttpResponse<String> response = Http.send(Http.bearer(request, admin).build());

    // Assert
    assertThat(response.statusCode()).as(response.body()).isEqualTo(404);
    assertThat(response.body()).doesNotContain("\"exchanges\"");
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

  private void lastExchangeAt(String person, String inSpace, String airlock, String id, String at) {
    int updated =
        db.sql(
                "UPDATE conversations SET last_exchange_at = ? WHERE space = ? AND airlock = ?"
                    + " AND subject = ? AND conversation_id = ?")
            .params(Timestamp.from(Instant.parse(at)), inSpace, airlock, subject(person), id)
            .update();
    assertThat(updated).isEqualTo(1);
  }

  /**
   * The airlock's form saved again, keeping conversations or not, for its days or the install's.
   */
  private void saveConversations(String airlock, boolean keep, Integer days) {
    String form =
        "{\"id\":\"%s\",\"name\":\"%s\",\"callers\":[\"*\"],\"conversations\":{\"keep\":%s,"
                .formatted(airlock, airlock, keep)
            + "\"retention_days\":%s}}".formatted(days);
    HttpResponse<String> saved =
        pod.api("PUT", admin, "/v1/spaces/" + space + "/airlocks/" + airlock, form);
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
  }

  /** The counts, as the admin asks for them on the API port. */
  private HttpResponse<String> stats(String inSpace, String airlock) {
    return pod.api("GET", admin, path(inSpace, airlock), null);
  }

  private static String path(String inSpace, String airlock) {
    return "/v1/spaces/" + inSpace + "/airlocks/" + airlock + "/conversations/stats";
  }
}
