package com.reportix.aisolate.airlock.domain.openai;

import com.reportix.aisolate.airlock.domain.gateway.AnswerRelay;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;
import tools.jackson.core.JsonGenerator;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What an airlock writes in OpenAI's chat completion format: a completion, a stream's chunks, the
 * error object of a refusal and the model list. The bytes are pinned for both runtimes by {@code
 * conformance/cases/openai/answer.json}.
 *
 * <p>A completion and a stream's last chunk carry the chat endpoint's JSON answer as {@code
 * aisolate}, in the bytes that endpoint writes: it is never read, so nothing in it is lost or
 * rewritten on the way, and a caller can compare the two. The keys go in OpenAI's order: {@code
 * id}, {@code object}, {@code created}, {@code model}, {@code choices}, then {@code usage} and
 * {@code aisolate}; a choice's {@code index}, {@code message} or {@code delta}, {@code
 * finish_reason}.
 *
 * <p>A stream is OpenAI's with its usage asked for: the content chunk holds the one choice, whole,
 * and the last chunk none, as OpenAI's own usage chunk. OpenAI's Java client's stream accumulator
 * takes a chunk that carries {@code usage} for that chunk, and throws when it holds a choice too.
 */
@Component
public final class Completions {

  /** The payload of a stream's last event, once the exchange ended whole. */
  public static final String DONE = "[DONE]";

  private final JsonMapper jsonMapper;

  /**
   * @param jsonMapper the pod's, which writes the chat endpoint's answer too
   */
  public Completions(JsonMapper jsonMapper) {
    this.jsonMapper = jsonMapper;
  }

  /**
   * What a completion and each of its chunks begin with.
   *
   * @param id {@code chatcmpl-} and the exchange's trace id
   * @param created the second the request arrived
   * @param model the airlock's id, the one model it answers as
   */
  public record Header(String id, long created, String model) {}

  /**
   * @param traceId the exchange's trace id; null when nothing traces it, and the id then the 32 hex
   *     digits of a random UUID, as a gateway makes its own
   */
  public static Header header(String traceId, Instant arrived, String model) {
    String trace = traceId != null ? traceId : UUID.randomUUID().toString().replace("-", "");
    return new Header("chatcmpl-" + trace, arrived.getEpochSecond(), model);
  }

  /**
   * A {@code chat.completion}: the answer, the usage and the answer document.
   *
   * @param promptTokens the input tokens summed over the exchange's model calls; null when the
   *     provider reported none
   * @param completionTokens the output tokens, likewise
   * @param document the chat endpoint's JSON answer, as its mapper wrote it
   */
  public byte[] completion(
      Header header,
      String content,
      Integer promptTokens,
      Integer completionTokens,
      byte[] document) {
    // A null would write a message without its answer
    Objects.requireNonNull(content, "content");
    return write(json -> {
      head(json, header, "chat.completion");
      choices(json, "message", content);
      tail(json, promptTokens, completionTokens, document);
    });
  }

  /**
   * A stream's one content chunk: the role and the whole answer, and {@code stop}, since the answer
   * is whole; no {@code usage}, which the last chunk carries.
   */
  public String contentChunk(Header header, String content) {
    Objects.requireNonNull(content, "content");
    return text(
        write(json -> {
          head(json, header, "chat.completion.chunk");
          choices(json, "delta", content);
          json.writeEndObject();
        }));
  }

  /**
   * A stream's last chunk: no choice ({@code "choices": []}), the usage and the answer document,
   * the shape of OpenAI's own usage chunk; the usage is always there, whatever {@code
   * stream_options} asked.
   *
   * @see #completion
   */
  public String lastChunk(
      Header header, Integer promptTokens, Integer completionTokens, byte[] document) {
    return text(
        write(json -> {
          head(json, header, "chat.completion.chunk");
          json.writeName("choices");
          json.writeStartArray();
          json.writeEndArray();
          tail(json, promptTokens, completionTokens, document);
        }));
  }

  /**
   * OpenAI's error object for a refusal, whose status the caller is answered with. Its message is
   * the caller's sentence, never the exception's own.
   */
  public ObjectNode error(CompletionRefusal refusal) {
    return AnswerRelay.error(
        refusal.callerMessage(), refusal.type(), refusal.param(), refusal.code());
  }

  /** OpenAI's model list: each model by its id, owned by AIsolate, created at 0. */
  public ObjectNode modelList(List<String> ids) {
    ObjectNode list = jsonMapper.createObjectNode();
    list.put("object", "list");
    ArrayNode data = list.putArray("data");
    for (String id : ids) {
      ObjectNode model = data.addObject();
      model.put("id", id);
      model.put("object", "model");
      model.put("created", 0);
      model.put("owned_by", "aisolate");
    }
    return list;
  }

  /** Opens the object, with the fields a completion and each chunk begin with. */
  private static void head(JsonGenerator json, Header header, String object) {
    json.writeStartObject();
    json.writeStringProperty("id", header.id());
    json.writeStringProperty("object", object);
    json.writeNumberProperty("created", header.created());
    json.writeStringProperty("model", header.model());
  }

  /**
   * The one choice: the whole answer, the assistant's, and {@code stop}.
   *
   * @param member {@code message} in a completion, {@code delta} in a chunk
   */
  private static void choices(JsonGenerator json, String member, String content) {
    json.writeName("choices");
    json.writeStartArray();
    json.writeStartObject();
    json.writeNumberProperty("index", 0);
    json.writeName(member);
    json.writeStartObject();
    json.writeStringProperty("role", "assistant");
    json.writeStringProperty("content", content);
    json.writeEndObject();
    json.writeStringProperty("finish_reason", "stop");
    json.writeEndObject();
    json.writeEndArray();
  }

  /**
   * The usage, null when the provider reported neither count, and the answer document; then closes
   * the object.
   */
  private static void tail(
      JsonGenerator json, Integer promptTokens, Integer completionTokens, byte[] document) {
    if (promptTokens == null && completionTokens == null) {
      json.writeNullProperty("usage");
    } else {
      int prompt = promptTokens == null ? 0 : promptTokens;
      int completion = completionTokens == null ? 0 : completionTokens;
      json.writeName("usage");
      json.writeStartObject();
      json.writeNumberProperty("prompt_tokens", prompt);
      json.writeNumberProperty("completion_tokens", completion);
      json.writeNumberProperty("total_tokens", prompt + completion);
      json.writeEndObject();
    }
    json.writeName("aisolate");
    // The mapper writes well-formed UTF-8, which decodes and encodes back to the same bytes
    json.writeRawValue(text(document));
    json.writeEndObject();
  }

  /**
   * One object, in UTF-8. Every body is written to bytes, a chunk's too, so that each escapes
   * alike: a lone surrogate in the answer is written as its escape, where a writer of characters
   * would pass it on as itself, which no UTF-8 encodes.
   */
  private byte[] write(Consumer<JsonGenerator> body) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try (JsonGenerator json = jsonMapper.createGenerator(out)) {
      body.accept(json);
    }
    return out.toByteArray();
  }

  private static String text(byte[] utf8) {
    return new String(utf8, StandardCharsets.UTF_8);
  }
}
