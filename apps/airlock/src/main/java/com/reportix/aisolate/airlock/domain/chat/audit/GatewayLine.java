package com.reportix.aisolate.airlock.domain.chat.audit;

import com.fasterxml.jackson.annotation.JsonValue;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import java.util.Objects;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * A gateway's two audit lines for one request ({@code
 * conformance/cases/audit/gateway-line.schema.json}): the {@link Request} line, in the pod's buffer
 * before the model is called, and the {@link Answer} line, when the call ends. A request line
 * without its answer line means the pod stopped mid-call. A request the gateway turns away writes
 * an {@link AuditEvent#refusal} instead.
 *
 * <p>The components go in the order the line is written. {@link AuditLog} seals each line, {@code
 * request} or {@code answer} its one part (a development install's pod writes it in clear, that
 * field in place), and puts {@code text} after {@code client}: a gateway's lines have no {@code
 * conversation}. Every field the line's kind has is always written, null when it has nothing. A
 * line the schema would refuse for a missing field is refused when made, its message naming the
 * field, so the backend never receives one.
 */
public sealed interface GatewayLine permits GatewayLine.Request, GatewayLine.Answer {

  String REQUEST = "gateway_request";
  String ANSWER = "gateway_answer";

  String space();

  String airlock();

  String version();

  /**
   * The answer line's {@code ts}: when the call ended, and at least one millisecond after its
   * request line's, to the millisecond. The two lines share the trace id and the person's key; with
   * one {@code ts} too, a part's additional authenticated data would be the same on both, and the
   * request line's {@code sealed} put on its answer line would open there.
   *
   * @param requestTs the request line's {@code ts}, to the millisecond or not
   * @param end when the call ended, by a clock that may have been set back since
   */
  static Instant answerTs(Instant requestTs, Instant end) {
    // One millisecond added before truncating moves the truncated value by exactly one
    Instant earliest = requestTs.plusMillis(1);
    return (end.isAfter(earliest) ? end : earliest).truncatedTo(ChronoUnit.MILLIS);
  }

  /**
   * @param id the gateway's id of the model, one of its models
   * @param name the catalogue's name of it, which its server is asked for
   * @param provider the catalogue's provider of it
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Model(String id, String name, String provider) {

    public Model {
      Objects.requireNonNull(id, "model id");
      Objects.requireNonNull(name, "model name");
      Objects.requireNonNull(provider, "model provider");
    }
  }

  /**
   * The request line's model with the token counts its server reported, which the backend reads as
   * it reads an airlock's.
   *
   * @param inputTokens null when the model's server reported none
   * @param outputTokens null when the model's server reported none
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record AnsweredModel(
      String id, String name, String provider, Integer inputTokens, Integer outputTokens) {

    public AnsweredModel {
      Objects.requireNonNull(id, "model id");
      Objects.requireNonNull(name, "model name");
      Objects.requireNonNull(provider, "model provider");
    }
  }

  /** How the call ended. */
  enum Outcome {
    /** The answer was delivered whole. */
    ANSWERED,
    /** The model's server rejected the request, failed or could not be reached. */
    UPSTREAM_ERROR,
    /** The answer passed {@code platform.gateway.maxAnswerBytes} and was cut. */
    CUT,
    /** The caller left. */
    ABORTED,
    /** The model was too slow. */
    TIMEOUT;

    @JsonValue
    public String json() {
      return name().toLowerCase(Locale.ROOT);
    }
  }

  /**
   * Written before the model is called; it has no outcome.
   *
   * @param ts when the gateway began admitting the request, kept to the millisecond
   * @param user who the line is about, and whose key seals it: the token's e-mail, else its {@code
   *     sub}, else the subject a machine client asserted
   * @param client the token's {@code azp}
   * @param assertedBy the machine client that named the person; null when nobody asserted one
   * @param messageCount how many messages the request holds
   * @param toolCount how many tools the request offers the model: never {@code tools}, which
   *     AuditSeal reads as a line's tool calls
   * @param requestBytes the size of the body as received
   * @param request the body as received, the one JSON value that was checked and sent: sealed
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Request(
      Instant ts,
      String event,
      String traceId,
      String space,
      String airlock,
      String version,
      String revision,
      String user,
      String client,
      String assertedBy,
      Model model,
      boolean stream,
      int messageCount,
      int toolCount,
      long requestBytes,
      JsonNode request)
      implements GatewayLine {

    public Request {
      ts = Objects.requireNonNull(ts, "ts").truncatedTo(ChronoUnit.MILLIS);
      if (!REQUEST.equals(event)) throw new IllegalArgumentException("event: " + REQUEST);
      requireIdentifiers(space, airlock, version, revision, user);
      Objects.requireNonNull(model, "model");
      Objects.requireNonNull(request, "request");
    }

    /** The request line, its {@code event} {@value GatewayLine#REQUEST}. */
    public static Request of(
        Instant ts,
        String traceId,
        String space,
        String airlock,
        String version,
        String revision,
        String user,
        String client,
        String assertedBy,
        Model model,
        boolean stream,
        int messageCount,
        int toolCount,
        long requestBytes,
        JsonNode request) {
      return new Request(
          ts,
          REQUEST,
          traceId,
          space,
          airlock,
          version,
          revision,
          user,
          client,
          assertedBy,
          model,
          stream,
          messageCount,
          toolCount,
          requestBytes,
          request);
    }
  }

  /**
   * Written when the call ends, with its request line's identifiers.
   *
   * @param ts when the call ended: {@link GatewayLine#answerTs}, kept to the millisecond
   * @param status the HTTP status the caller got; null when the caller left before any status was
   *     sent
   * @param toolCallCount how many tool calls the model asked for
   * @param answerBytes the size of the {@code answer} part: the UTF-8 length of the canonical JSON
   *     of the assistant's message as delivered, or of the same with each decimal written in full,
   *     whichever is longer
   * @param durationMs how long the request took
   * @param answer the assistant's message as delivered, its text and tool calls: sealed; null when
   *     none was delivered
   */
  @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
  record Answer(
      Instant ts,
      String event,
      String traceId,
      String space,
      String airlock,
      String version,
      String revision,
      String user,
      String client,
      String assertedBy,
      AnsweredModel model,
      boolean stream,
      Outcome outcome,
      Integer status,
      int toolCallCount,
      long answerBytes,
      long durationMs,
      JsonNode answer)
      implements GatewayLine {

    public Answer {
      ts = Objects.requireNonNull(ts, "ts").truncatedTo(ChronoUnit.MILLIS);
      if (!ANSWER.equals(event)) throw new IllegalArgumentException("event: " + ANSWER);
      requireIdentifiers(space, airlock, version, revision, user);
      Objects.requireNonNull(model, "model");
      Objects.requireNonNull(outcome, "outcome");
    }

    /** The answer line, its {@code event} {@value GatewayLine#ANSWER}. */
    public static Answer of(
        Instant ts,
        String traceId,
        String space,
        String airlock,
        String version,
        String revision,
        String user,
        String client,
        String assertedBy,
        AnsweredModel model,
        boolean stream,
        Outcome outcome,
        Integer status,
        int toolCallCount,
        long answerBytes,
        long durationMs,
        JsonNode answer) {
      return new Answer(
          ts,
          ANSWER,
          traceId,
          space,
          airlock,
          version,
          revision,
          user,
          client,
          assertedBy,
          model,
          stream,
          outcome,
          status,
          toolCallCount,
          answerBytes,
          durationMs,
          answer);
    }
  }

  /** The readable identifiers the schema requires as text; the trace id and client may be null. */
  private static void requireIdentifiers(
      String space, String airlock, String version, String revision, String user) {
    Objects.requireNonNull(space, "space");
    Objects.requireNonNull(airlock, "airlock");
    Objects.requireNonNull(version, "version");
    Objects.requireNonNull(revision, "revision");
    Objects.requireNonNull(user, "user");
  }
}
