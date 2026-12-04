package com.reportix.aisolate.airlock.domain.gateway;

import com.reportix.aisolate.airlock.domain.chat.audit.GatewayLine.Outcome;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The relay of one call: it answers the caller once, keeps what was delivered for the answer line,
 * and holds the answer to {@code maxAnswerBytes}. It knows what the route cannot: whether the
 * answer was cut, whether the caller left, and the status the caller got.
 */
final class RelayedAnswer implements AnswerRelay {

  private static final String DONE = "[DONE]";

  private final CallerChannel caller;
  private final long maxAnswerBytes;
  private final boolean usageAsked;
  private final JsonMapper jsonMapper;
  private final AnswerAssembly delivered = new AnswerAssembly();

  /** The status the caller was sent; null until then. */
  private Integer sent;

  private boolean streaming;

  /** The stream ended for the caller: {@code [DONE]}, or an error chunk. */
  private boolean ended;

  private boolean cut;
  private boolean gone;

  /** A plain answer held a number no reader of the trail reads back once written in full. */
  private boolean unreadable;

  /**
   * @param maxAnswerBytes {@code platform.gateway.maxAnswerBytes}: the largest message relayed,
   *     measured as the answer line's {@code answer_bytes} ({@link WrittenInFull#length})
   * @param usageAsked whether the caller asked for a stream's token counts, which the model's
   *     server is always asked for
   */
  RelayedAnswer(
      CallerChannel caller, long maxAnswerBytes, boolean usageAsked, JsonMapper jsonMapper) {
    this.caller = caller;
    this.maxAnswerBytes = maxAnswerBytes;
    this.usageAsked = usageAsked;
    this.jsonMapper = jsonMapper;
  }

  /**
   * The answer's body as it came, unless its message passes the limit in its canonical form or with
   * each decimal written in full: then the caller gets 502 {@code answer_too_large} and nothing of
   * it, which the line says by holding no answer. A message holding a number longer than {@value
   * WrittenInFull#MAX_NUMBER_LENGTH} characters written in full, which no reader of the trail would
   * read back from a line in clear, is the server's failure: 502 {@code upstream_error}, nothing of
   * it relayed, and no answer on the line. The server's counts are kept either way: the model spent
   * the tokens.
   */
  @Override
  public void answer(ObjectNode completion, byte[] body) {
    delivered.usage(completion.get("usage"));
    JsonNode message = completion.path("choices").path(0).path("message");
    if (message instanceof ObjectNode object && !WrittenInFull.readable(object)) {
      unreadable = true;
      send(
          502,
          bytes(
              AnswerRelay.upstreamError(
                  "the model's answer holds a number no audit line could keep")));
      return;
    }
    delivered.set(message instanceof ObjectNode object ? object : null);
    if (delivered.size() > maxAnswerBytes) {
      delivered.set(null);
      cut = true;
      send(502, bytes(AnswerRelay.answerTooLarge()));
      return;
    }
    send(200, body);
  }

  @Override
  public boolean open() {
    answered(200);
    streaming = true;
    gone = !caller.openStream();
    return !gone;
  }

  /**
   * A chunk is recorded once it was written to the caller: one whose write failed most likely never
   * reached it. The chunk that would pass the limit is not sent: the stream ends with the error,
   * and the line holds what came before it, within the limit.
   */
  @Override
  public boolean chunk(ObjectNode chunk, String data) {
    if (!streaming || ended || gone) {
      throw new IllegalStateException("no stream is open to the caller");
    }
    if (!usageAsked && usageAlone(chunk)) {
      // Asked for the line, not by the caller: kept, not relayed
      delivered.add(chunk);
      return true;
    }
    if (delivered.sizeWith(chunk) > maxAnswerBytes) {
      cut = true;
      end(AnswerRelay.answerTooLarge());
      return false;
    }
    if (!caller.event(data)) {
      gone = true;
      return false;
    }
    delivered.add(chunk);
    return true;
  }

  @Override
  public void done() {
    if (!streaming || ended) {
      throw new IllegalStateException("no stream is open to the caller");
    }
    ended = true;
    gone = gone || !caller.event(DONE);
  }

  @Override
  public void reject(int status, ObjectNode error) {
    if (streaming) {
      if (ended) {
        throw new IllegalStateException("the stream to the caller has ended");
      }
      end(error);
      return;
    }
    send(status, bytes(error));
  }

  @Override
  public AnswerAssembly delivered() {
    return delivered;
  }

  /**
   * How the call ended, its status the one the caller got: 200 once a stream was opened, whatever
   * error chunk followed. The outcome is the route's, unless the answer was cut, or the caller left
   * before an answer reached it, which the route cannot tell apart. A route that answered nobody,
   * or threw, failed in the pod: the caller gets 502 {@code upstream_error} if nothing was sent, or
   * that error as the stream's last chunk.
   *
   * @param reported the route's ending; null when it threw
   */
  Ending ending(Ending reported) {
    if (sent == null) {
      reject(502, unrelayed());
      return new Ending(Outcome.UPSTREAM_ERROR, 502);
    }
    if (cut) return new Ending(Outcome.CUT, sent);
    if (unreadable) return new Ending(Outcome.UPSTREAM_ERROR, sent);
    if (reported == null) {
      if (streaming && !ended && !gone) end(unrelayed());
      return new Ending(Outcome.UPSTREAM_ERROR, sent);
    }
    // A failure stays the failure it was, whoever was still listening to hear of it
    if (gone && reported.outcome() == Outcome.ANSWERED) return new Ending(Outcome.ABORTED, sent);
    return new Ending(reported.outcome(), sent);
  }

  /** The chunk of the token counts alone, which the servers send last when asked: no choice. */
  private static boolean usageAlone(ObjectNode chunk) {
    return chunk.path("usage").isObject() && chunk.path("choices").isEmpty();
  }

  private static ObjectNode unrelayed() {
    return AnswerRelay.upstreamError("the model's answer could not be relayed");
  }

  /** The stream's last chunk: an error object, as one event. */
  private void end(ObjectNode error) {
    ended = true;
    gone = gone || !caller.event(jsonMapper.writeValueAsString(error));
  }

  /**
   * Once: a second answer is a route's mistake, refused rather than sent after the first. A caller
   * gone while the body was written may have had any of it, so what was written stays recorded.
   */
  private void send(int status, byte[] body) {
    answered(status);
    gone = !caller.json(status, body);
  }

  private void answered(int status) {
    if (sent != null) {
      throw new IllegalStateException("the caller was answered already");
    }
    sent = status;
  }

  private byte[] bytes(ObjectNode error) {
    return jsonMapper.writeValueAsBytes(error);
  }
}
