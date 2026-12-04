package com.reportix.aisolate.airlock.domain.gateway;

import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine.Outcome;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The relay of one call: it answers the caller once, keeps what was delivered for the answer line,
 * and holds a plain answer to {@code maxAnswerBytes}. It knows what the route cannot: whether the
 * answer was cut, and whether the caller left.
 */
final class RelayedAnswer implements AnswerRelay {

  private final CallerChannel caller;
  private final long maxAnswerBytes;
  private final JsonMapper jsonMapper;
  private final AnswerAssembly delivered = new AnswerAssembly();

  /** The status the caller was sent; null until then. */
  private Integer sent;

  private boolean cut;
  private boolean gone;

  /**
   * @param maxAnswerBytes {@code platform.gateway.maxAnswerBytes}: the largest message relayed,
   *     measured as the answer line's {@code answer_bytes}
   */
  RelayedAnswer(CallerChannel caller, long maxAnswerBytes, JsonMapper jsonMapper) {
    this.caller = caller;
    this.maxAnswerBytes = maxAnswerBytes;
    this.jsonMapper = jsonMapper;
  }

  /**
   * The answer's body as it came, unless its message passes the limit: then the caller gets 502
   * {@code answer_too_large} and nothing of it, which the line says by holding no answer. The
   * server's counts are kept either way: the model spent the tokens.
   */
  @Override
  public void answer(ObjectNode completion, byte[] body) {
    delivered.usage(completion.get("usage"));
    JsonNode message = completion.path("choices").path(0).path("message");
    delivered.set(message instanceof ObjectNode object ? object : null);
    if (delivered.size() > maxAnswerBytes) {
      delivered.set(null);
      cut = true;
      send(
          502,
          bytes(
              AnswerRelay.error(
                  "the answer is larger than this gateway relays",
                  "server_error",
                  null,
                  "answer_too_large")));
      return;
    }
    send(200, body);
  }

  @Override
  public boolean open() {
    throw new UnsupportedOperationException("a streamed answer is not relayed yet");
  }

  @Override
  public boolean chunk(ObjectNode chunk, String data) {
    throw new UnsupportedOperationException("a streamed answer is not relayed yet");
  }

  @Override
  public void done() {
    throw new UnsupportedOperationException("a streamed answer is not relayed yet");
  }

  @Override
  public void reject(int status, ObjectNode error) {
    send(status, bytes(error));
  }

  @Override
  public AnswerAssembly delivered() {
    return delivered;
  }

  /**
   * How the call ended: as the route reported it, unless the answer was cut, or the caller left
   * before an answer reached it, which the route cannot tell apart. A route that answered nobody,
   * or threw, failed in the pod: the caller gets 502 {@code upstream_error} if nothing was sent.
   *
   * @param reported the route's ending; null when it threw
   */
  Ending ending(Ending reported) {
    if (sent == null) {
      reject(
          502,
          AnswerRelay.error(
              "the model's answer could not be relayed", "server_error", null, "upstream_error"));
      return new Ending(Outcome.UPSTREAM_ERROR, 502);
    }
    if (cut) return new Ending(Outcome.CUT, sent);
    if (reported == null) return new Ending(Outcome.UPSTREAM_ERROR, sent);
    // A failure stays the failure it was, whoever was still listening to hear of it
    if (gone && reported.outcome() == Outcome.ANSWERED) return new Ending(Outcome.ABORTED, sent);
    return reported;
  }

  /**
   * Once: a second answer is a route's mistake, refused rather than sent after the first. A caller
   * gone while the body was written may have had any of it, so what was written stays recorded.
   */
  private void send(int status, byte[] body) {
    if (sent != null) {
      throw new IllegalStateException("the caller was answered already");
    }
    sent = status;
    gone = !caller.json(status, body);
  }

  private byte[] bytes(ObjectNode error) {
    return jsonMapper.writeValueAsBytes(error);
  }
}
