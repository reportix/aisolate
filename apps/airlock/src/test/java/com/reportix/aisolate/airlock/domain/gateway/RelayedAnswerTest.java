package com.reportix.aisolate.airlock.domain.gateway;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine.Outcome;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The endings a route does not report itself, which the relay decides from what reached the caller:
 * a route that threw or answered nobody, a stream the caller left, a rejection once a stream was
 * open.
 */
class RelayedAnswerTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();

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
