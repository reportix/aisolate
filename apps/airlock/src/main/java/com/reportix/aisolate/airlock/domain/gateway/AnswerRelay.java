package com.reportix.aisolate.airlock.domain.gateway;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Where a route hands what the model's server answered, for the caller and for the answer line. A
 * route answers once: a plain answer, a stream, or a rejection.
 *
 * <p>The gateway's own error objects are made here, each in the gateway's words, never the model's
 * server's: the routes, the relay and the service share them.
 */
public interface AnswerRelay {

  /**
   * A plain answer.
   *
   * @param completion the {@code chat.completion} as parsed, which the line reads its message and
   *     token counts from
   * @param body what the caller is sent: a forwarded answer's bytes as its server wrote them, or
   *     the JSON of one the gateway made
   */
  void answer(ObjectNode completion, byte[] body);

  /**
   * Opens the stream to the caller, status 200; from then on a {@link #reject} is the stream's last
   * chunk.
   *
   * @return false when the caller is gone
   */
  boolean open();

  /**
   * One chunk of the stream, relayed as received, but for the chunk of the token counts alone when
   * the caller did not ask for them; and not relayed when it would take the answer past {@code
   * maxAnswerBytes}: the stream then ends with an error chunk {@code answer_too_large}.
   *
   * @param chunk the {@code chat.completion.chunk} as parsed
   * @param data its payload as received
   * @return false to stop: the caller left, or the answer passed its limit
   */
  boolean chunk(ObjectNode chunk, String data);

  /** The stream ended whole: {@code [DONE]}. */
  void done();

  /**
   * The caller gets this status and OpenAI's error object instead of an answer; once the stream is
   * open, the error object as its last chunk, the status it was opened with kept.
   *
   * @param error {@code {"error": {"message", "type", "param", "code"}}}, as {@link #error} makes
   *     it or as the model's server wrote it
   */
  void reject(int status, ObjectNode error);

  /** What has been delivered so far, with the token counts the model's server reported. */
  AnswerAssembly delivered();

  /** OpenAI's error object: {@code {"error": {"message", "type", "param", "code"}}}. */
  static ObjectNode error(String message, String type, String param, String code) {
    ObjectNode body = JsonNodeFactory.instance.objectNode();
    ObjectNode error = body.putObject("error");
    error.put("message", message);
    error.put("type", type);
    error.put("param", param);
    error.put("code", code);
    return body;
  }

  /** {@code answer_too_large}, with 502: the answer passed {@code maxAnswerBytes}. */
  static ObjectNode answerTooLarge() {
    return error(
        "the answer is larger than this gateway relays", "server_error", null, "answer_too_large");
  }

  /** {@code timeout}, with 504: the model read timeout or the exchange's maximum duration. */
  static ObjectNode timedOut() {
    return error("the model's server did not answer in time", "server_error", null, "timeout");
  }

  /**
   * {@code credentials_refused}, with 502: the model's server refused the catalogue's credentials,
   * whose words, which may quote the key masked or name the account, are withheld.
   */
  static ObjectNode credentialsRefused() {
    return error(
        "the model's server refused the credentials AIsolate holds for it",
        "server_error",
        null,
        "credentials_refused");
  }

  /** {@code upstream_error}, with 502: the model's server cannot be reached. */
  static ObjectNode unreachable() {
    return upstreamError("the model's server cannot be reached");
  }

  /**
   * {@code upstream_error}, with 502: the model's server or the call to it failed.
   *
   * @param message what failed, in the gateway's words
   */
  static ObjectNode upstreamError(String message) {
    return error(message, "server_error", null, "upstream_error");
  }
}
