package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.infrastructure.security.UserTokens;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.config.AuditIngestToken;
import com.reportix.aisolate.identity.testing.Http;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What an airlock pod does with conversations on the ingest port (C2, C4, H3, H5), and the space it
 * asks in, made through the API by an admin. Tickets are also signed here, as the contract says,
 * apart from the backend's code: for the tests that need one the backend would not issue.
 */
final class ConversationPod {

  static final JsonMapper JSON = JsonMapper.builder().build();

  /** As the pod sends it: an OpenTelemetry trace id. */
  static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";

  private static final String TICKET_LABEL = "aisolate-conversation-ticket/v1";

  /** A space by its id, whose LLM granite its versions answer with; nothing runs in the tests. */
  private static final String SPACE_FORM =
      "{\"id\":\"%s\",\"name\":\"%s\",\"llms\":[{\"id\":\"granite\",\"provider\":\"ollama\","
          + "\"url\":\"http://ollama:11434\",\"model\":\"granite4.1:8b\"}]}";

  private final int apiPort;
  private final int ingestPort;

  ConversationPod(int apiPort, int ingestPort) {
    this.apiPort = apiPort;
    this.ingestPort = ingestPort;
  }

  /**
   * A space of its own, with an LLM, and in it the airlocks named, each keeping conversations or
   * not, each with the versions v1 and v2.
   */
  String space(String admin, Map<String, Boolean> keeps) {
    String space = "cv" + UUID.randomUUID().toString().substring(0, 8);
    created(api("POST", admin, "/v1/spaces", SPACE_FORM.formatted(space, space)));
    keeps.forEach((airlock, keep) -> {
      created(api("POST", admin, "/v1/spaces/" + space + "/airlocks", airlockForm(airlock, keep)));
      for (String version : new String[] {"v1", "v2"}) {
        created(
            api(
                "POST",
                admin,
                "/v1/spaces/" + space + "/airlocks/" + airlock + "/versions",
                "{\"version\":\"" + version + "\",\"llm\":\"granite\"}"));
      }
    });
    return space;
  }

  /** The airlock's form saved again, keeping conversations or not. */
  void keep(String admin, String space, String airlock, boolean keep) {
    HttpResponse<String> saved =
        api(
            "PUT",
            admin,
            "/v1/spaces/" + space + "/airlocks/" + airlock,
            airlockForm(airlock, keep));
    assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);
  }

  static String ingestToken(String space, String airlock, String version) {
    return AuditIngestToken.of(BackendTestConfig.INGEST_KEY, space, airlock, version);
  }

  /** The open's body; without the key {@code conversation} when none is named. */
  static String openBody(String space, String airlock, String version, String conversation) {
    ObjectNode body =
        JSON.createObjectNode().put("space", space).put("airlock", airlock).put("version", version);
    if (conversation != null) {
      body.put("conversation", conversation);
    }
    return body.toString();
  }

  /** The append's body, as a test may change it before it is sent. */
  static ObjectNode appendJson(String ticket, Instant at, String question) {
    return JSON.createObjectNode()
        .put("ticket", ticket)
        .put("at", at.toString())
        .put("trace_id", TRACE_ID)
        .put("question", question);
  }

  static String appendBody(String ticket, Instant at, String question) {
    return appendJson(ticket, at, question).toString();
  }

  /** {@code POST …/open}: the bearer when given, the person's token in its header when given. */
  HttpResponse<String> open(String ingestToken, String userToken, String body) {
    HttpRequest.Builder request = ingest("/v1/conversations/open", ingestToken, body);
    if (userToken != null) {
      request.header(UserTokens.HEADER, userToken);
    }
    return Http.send(request.build());
  }

  /** {@code POST …/exchanges}, with no person's token. */
  HttpResponse<String> append(String ingestToken, String body) {
    return append(ingestToken, null, body);
  }

  /** {@code POST …/exchanges} with a person's token all the same, which the append never reads. */
  HttpResponse<String> append(String ingestToken, String userToken, String body) {
    HttpRequest.Builder request = ingest("/v1/conversations/exchanges", ingestToken, body);
    if (userToken != null) {
      request.header(UserTokens.HEADER, userToken);
    }
    return Http.send(request.build());
  }

  /**
   * A history request of H5, no body: the bearer when given, the person's token in its header when
   * given; pathAndQuery from {@code /v1/conversations} on, its query as given.
   */
  HttpResponse<String> history(
      String method, String ingestToken, String userToken, String pathAndQuery) {
    HttpRequest.Builder request =
        Http.bearer(
            HttpRequest.newBuilder(URI.create("http://localhost:" + ingestPort + pathAndQuery))
                .method(method, HttpRequest.BodyPublishers.noBody()),
            ingestToken);
    if (userToken != null) {
      request.header(UserTokens.HEADER, userToken);
    }
    return Http.send(request.build());
  }

  /** The ticket of an open that must succeed. */
  String ticket(String ingestToken, String userToken, String body) {
    HttpResponse<String> opened = open(ingestToken, userToken, body);
    assertThat(opened.statusCode()).as(opened.body()).isEqualTo(200);
    return JSON.readTree(opened.body()).path("ticket").asString();
  }

  /** An exchange stored as a pod stores it: an open, then the append with its ticket. */
  long store(String ingestToken, String userToken, String openBody, Instant at, String question) {
    return stored(
        append(ingestToken, appendBody(ticket(ingestToken, userToken, openBody), at, question)));
  }

  /** The same, the append carrying the exchange's answer document as text. */
  long store(
      String ingestToken,
      String userToken,
      String openBody,
      Instant at,
      String question,
      String answer) {
    return stored(
        append(
            ingestToken,
            appendJson(ticket(ingestToken, userToken, openBody), at, question)
                .put("answer", answer)
                .toString()));
  }

  private static long stored(HttpResponse<String> appended) {
    assertThat(appended.statusCode()).as(appended.body()).isEqualTo(201);
    return JSON.readTree(appended.body()).path("position").asLong();
  }

  /** The person a token names: its {@code sub}. */
  static String subject(String token) {
    String payload = token.split("\\.")[1];
    return JSON.readTree(Base64.getUrlDecoder().decode(payload)).path("sub").asString();
  }

  /** What a ticket says, as the contract writes it. */
  static ObjectNode payload(String ticket) {
    JsonNode payload =
        JSON.readTree(Base64.getUrlDecoder().decode(ticket.substring(0, ticket.indexOf('.'))));
    return (ObjectNode) payload;
  }

  /** A payload signed as the contract signs it, under the tests' ingest key. */
  static String signed(ObjectNode payload) {
    String encoded = base64url(JSON.writeValueAsString(payload).getBytes(StandardCharsets.UTF_8));
    byte[] key = hmac(bytes(BackendTestConfig.INGEST_KEY), bytes(TICKET_LABEL));
    return encoded + "." + base64url(hmac(key, bytes(encoded)));
  }

  /** A ticket of the contract's shape, for a person and a conversation of the test's choosing. */
  static String ticket(
      String space,
      String airlock,
      String version,
      String subject,
      String conversation,
      Instant expires) {
    return signed(
        JSON.createObjectNode()
            .put("id", UUID.randomUUID().toString().replace("-", ""))
            .put("space", space)
            .put("airlock", airlock)
            .put("version", version)
            .put("sub", subject)
            .put("conversation", conversation)
            .put("exp", expires.getEpochSecond()));
  }

  HttpResponse<String> api(String method, String bearer, String path, String body) {
    HttpRequest.Builder request =
        HttpRequest.newBuilder(URI.create("http://localhost:" + apiPort + path))
            .header("Content-Type", "application/json")
            .method(
                method,
                body == null
                    ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(body));
    return Http.send(Http.bearer(request, bearer).build());
  }

  private HttpRequest.Builder ingest(String path, String bearer, String body) {
    return Http.bearer(
        HttpRequest.newBuilder(URI.create("http://localhost:" + ingestPort + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body)),
        bearer);
  }

  private static String airlockForm(String airlock, boolean keep) {
    return "{\"id\":\"%s\",\"name\":\"%s\",\"callers\":[\"*\"],\"conversations\":{\"keep\":%s}}"
        .formatted(airlock, airlock, keep);
  }

  private static void created(HttpResponse<String> response) {
    assertThat(response.statusCode()).as(response.body()).isEqualTo(201);
  }

  private static byte[] hmac(byte[] key, byte[] message) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(message);
    } catch (GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String base64url(byte[] bytes) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
