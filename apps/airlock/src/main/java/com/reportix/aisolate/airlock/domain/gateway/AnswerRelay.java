package com.reportix.aisolate.airlock.domain.gateway;

import tools.jackson.databind.node.JsonNodeFactory;
import tools.jackson.databind.node.ObjectNode;

/**
 * Where a route hands what the model's server answered, for the caller and for the answer line. A
 * route answers once: a plain answer, a stream, or a rejection.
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

  /** Opens the stream to the caller; false when the caller is gone. */
  boolean open();

  /**
   * One chunk of the stream.
   *
   * @param chunk the {@code chat.completion.chunk} as parsed
   * @param data its payload as received
   * @return false to stop: the caller left, or the answer passed its limit
   */
  boolean chunk(ObjectNode chunk, String data);

  /** The stream ended whole. */
  void done();

  /**
   * The caller gets this status and OpenAI's error object instead of an answer.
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
}
