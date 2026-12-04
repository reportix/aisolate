package com.reportix.aisolate.airlock.domain.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.domain.chat.audit.AuditSeal;
import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine.Outcome;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The endings a route does not report itself, which the relay decides from what reached the caller:
 * a route that threw or answered nobody, a stream the caller left, a rejection once a stream was
 * open.
 */
class RelayedAnswerTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** As the model's server is read: decimals kept as written. */
  private static final JsonMapper EXACT =
      JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build();

  private static final String CHUNK =
      "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion.chunk\",\"created\":1,\"model\":\"m\","
          + "\"choices\":[{\"index\":0,\"delta\":{\"role\":\"assistant\",\"content\":\"Kestrel\"},"
          + "\"finish_reason\":null}]}";

  private final Caller caller = new Caller();

  private final RelayedAnswer relay = new RelayedAnswer(caller, 4096, false, JSON);

  @Test
  void givenARouteThatAnsweredNobody_whenTheCallEnds_then502UpstreamErrorToTheCaller() {
    // Act
    Ending ending = relay.ending(new Ending(Outcome.ANSWERED, 200));

    // Assert: the caller is not left without an answer
    assertThat(ending).isEqualTo(new Ending(Outcome.UPSTREAM_ERROR, 502));
    assertThat(caller.statuses).containsExactly(502);
    assertThat(code(caller.bodies.getFirst())).isEqualTo("upstream_error");
  }

  @Test
  void givenARouteThatThrewBeforeAnswering_whenTheCallEnds_then502UpstreamErrorToTheCaller() {
    // Act
    Ending ending = relay.ending(null);

    // Assert
    assertThat(ending).isEqualTo(new Ending(Outcome.UPSTREAM_ERROR, 502));
    assertThat(caller.statuses).containsExactly(502);
  }

  @Test
  void givenARouteThatThrewOnceItsStreamOpened_whenTheCallEnds_thenTheErrorIsTheLastChunk() {
    // Arrange
    relay.open();
    relay.chunk(chunk(), CHUNK);

    // Act
    Ending ending = relay.ending(null);

    // Assert: the stream's status stays 200, and it ends with the error, no [DONE]
    assertThat(ending).isEqualTo(new Ending(Outcome.UPSTREAM_ERROR, 200));
    assertThat(caller.events).hasSize(2);
    assertThat(code(caller.events.getLast())).isEqualTo("upstream_error");
    assertThat(caller.events).doesNotContain("[DONE]");
  }

  @Test
  void
      givenARejectionOnceTheStreamOpened_whenTheCallEnds_thenTheErrorIsTheLastChunkAndTheStatus200() {
    // Arrange
    relay.open();

    // Act
    relay.reject(504, AnswerRelay.timedOut());
    Ending ending = relay.ending(new Ending(Outcome.TIMEOUT, 504));

    // Assert: no JSON answer after the stream opened; the route's outcome, the stream's status
    assertThat(ending).isEqualTo(new Ending(Outcome.TIMEOUT, 200));
    assertThat(caller.statuses).isEmpty();
    assertThat(caller.events).hasSize(1);
    assertThat(code(caller.events.getFirst())).isEqualTo("timeout");
  }

  @Test
  void givenACallerGoneBeforeItsStreamOpened_whenTheRouteReportsAnAnswer_thenAborted() {
    // Arrange
    caller.gone = true;

    // Act
    boolean opened = relay.open();
    Ending ending = relay.ending(new Ending(Outcome.ANSWERED, 200));

    // Assert
    assertThat(opened).isFalse();
    assertThat(ending).isEqualTo(new Ending(Outcome.ABORTED, 200));
  }

  @Test
  void givenACallerGoneAsTheStreamsEndIsWritten_whenTheRouteReportsAnAnswer_thenAborted() {
    // Arrange: every chunk reached the caller; [DONE] did not
    relay.open();
    relay.chunk(chunk(), CHUNK);
    caller.refusing = "[DONE]";

    // Act
    relay.done();
    Ending ending = relay.ending(new Ending(Outcome.ANSWERED, 200));

    // Assert: what was delivered stays recorded
    assertThat(ending).isEqualTo(new Ending(Outcome.ABORTED, 200));
    assertThat(relay.delivered().message().path("content").asString()).isEqualTo("Kestrel");
  }

  /** A plain completion whose message holds {@code extra}, as the model's server is read. */
  private static ObjectNode completion(String extra) {
    return (ObjectNode)
        EXACT.readTree(
            "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\",\"choices\":[{\"index\":0,"
                + "\"message\":{\"role\":\"assistant\",\"content\":\"Kestrel.\""
                + extra
                + "},\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":21,\"completion_tokens\":7}}");
  }

  /** What the message weighs once each decimal is written in full, as the backend stores it. */
  private static long inFull(ObjectNode completion, int decimals) {
    return AuditSeal.canonical(completion.path("choices").path(0).path("message")).length
        + (long) decimals * (1000 - "1E+999".length());
  }

  @Test
  void givenAPlainAnswerAtTheLimitWrittenInFull_whenAnswered_thenRelayedAndOneByteLessCut() {
    // Arrange: a message whose one decimal is six characters canonically and a thousand in full
    ObjectNode completion = completion(",\"x\":1e999");
    long limit = inFull(completion, 1);
    RelayedAnswer atTheLimit = new RelayedAnswer(caller, limit, false, JSON);
    Caller other = new Caller();
    RelayedAnswer pastIt = new RelayedAnswer(other, limit - 1, false, JSON);

    // Act
    atTheLimit.answer(completion, JSON.writeValueAsBytes(completion));
    pastIt.answer(completion, JSON.writeValueAsBytes(completion));

    // Assert: past it, the existing answer too large, and no answer on the line
    assertThat(caller.statuses).containsExactly(200);
    assertThat(atTheLimit.delivered().size()).isEqualTo(limit);
    assertThat(other.statuses).containsExactly(502);
    assertThat(code(other.bodies.getFirst())).isEqualTo("answer_too_large");
    assertThat(pastIt.ending(new Ending(Outcome.ANSWERED, 200)))
        .isEqualTo(new Ending(Outcome.CUT, 502));
    assertThat(pastIt.delivered().message()).isNull();
  }

  @Test
  void givenAPlainAnswerHoldingANumberNoReaderReadsBackInFull_whenAnswered_then502UpstreamError() {
    // Arrange: 1e-10000 is eight characters as sent; no writer of the trail writes it in full
    ObjectNode completion = completion(",\"x\":1e-10000");

    // Act
    relay.answer(completion, JSON.writeValueAsBytes(completion));
    Ending ending = relay.ending(new Ending(Outcome.ANSWERED, 200));

    // Assert: not relayed, no answer on the line, the server's counts kept
    assertThat(caller.statuses).containsExactly(502);
    assertThat(code(caller.bodies.getFirst())).isEqualTo("upstream_error");
    assertThat(ending).isEqualTo(new Ending(Outcome.UPSTREAM_ERROR, 502));
    assertThat(relay.delivered().message()).isNull();
    assertThat(relay.delivered().outputTokens()).isEqualTo(7);
  }

  @Test
  void
      givenAPlainAnswerShorterWrittenInFull_whenAnswered_thenRelayedAtItsCanonicalLengthAndCutPast() {
    // Arrange: a hundred 12e1, each 1.2E+2 canonically and 120 written in full
    ObjectNode completion = completion(",\"x\":[" + ",12e1".repeat(100).substring(1) + "]");
    long canonical = AuditSeal.canonical(completion.path("choices").path(0).path("message")).length;
    RelayedAnswer atTheLimit = new RelayedAnswer(caller, canonical, false, JSON);
    Caller other = new Caller();
    RelayedAnswer pastIt = new RelayedAnswer(other, canonical - 1, false, JSON);

    // Act
    atTheLimit.answer(completion, JSON.writeValueAsBytes(completion));
    pastIt.answer(completion, JSON.writeValueAsBytes(completion));

    // Assert: one byte past it, though within it written in full, the existing answer too large
    assertThat(caller.statuses).containsExactly(200);
    assertThat(atTheLimit.delivered().size()).isEqualTo(canonical);
    assertThat(other.statuses).containsExactly(502);
    assertThat(code(other.bodies.getFirst())).isEqualTo("answer_too_large");
    assertThat(pastIt.ending(new Ending(Outcome.ANSWERED, 200)))
        .isEqualTo(new Ending(Outcome.CUT, 502));
    assertThat(pastIt.delivered().message()).isNull();
  }

  private static ObjectNode chunk() {
    return (ObjectNode) JSON.readTree(CHUNK);
  }

  private static String code(String error) {
    return JSON.readTree(error).path("error").path("code").asString();
  }

  /** The caller as the relay writes to it; gone, or gone for one event, when told. */
  private static final class Caller implements CallerChannel {

    private final List<Integer> statuses = new ArrayList<>();
    private final List<String> bodies = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private boolean gone;
    private String refusing;

    @Override
    public boolean json(int status, byte[] body) {
      statuses.add(status);
      bodies.add(new String(body, StandardCharsets.UTF_8));
      return !gone;
    }

    @Override
    public boolean openStream() {
      return !gone;
    }

    @Override
    public boolean event(String data) {
      if (gone || data.equals(refusing)) {
        return false;
      }
      events.add(data);
      return true;
    }
  }
}
