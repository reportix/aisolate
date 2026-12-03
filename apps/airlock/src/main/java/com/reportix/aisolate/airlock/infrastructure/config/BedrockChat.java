package com.reportix.aisolate.airlock.infrastructure.config;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.awscore.exception.AwsErrorDetails;
import software.amazon.awssdk.awscore.exception.AwsServiceException;
import software.amazon.awssdk.core.exception.SdkClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Spring AI's Converse model as the loop and a handler read it, as {@code OpenAiLlm}'s wrapper does
 * for OpenAI: what Converse refuses is left out of the request, the format request's schema is
 * adapted or dropped, and the SDK's exceptions become the plain messages of {@link CatalogLlm} or
 * Spring AI's own, by the AWS error code alone. The service's message is read only to recognise a
 * refused schema, and never kept: it can quote the conversation.
 */
final class BedrockChat implements ChatModel {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /**
   * The key or the signature not recognised. A Region the account has not enabled says the same.
   */
  private static final Set<String> CREDENTIALS =
      Set.of(
          "UnrecognizedClientException",
          "InvalidSignatureException",
          "SignatureDoesNotMatch",
          "IncompleteSignatureException",
          "MissingAuthenticationTokenException",
          "InvalidClientTokenId",
          "ExpiredTokenException");

  private static final Set<String> TRANSIENT =
      Set.of(
          "ThrottlingException",
          "ServiceQuotaExceededException",
          "ModelNotReadyException",
          "ModelTimeoutException",
          "ModelErrorException",
          "ServiceUnavailableException",
          "InternalServerException");

  private final ChatModel converse;
  private final LlmCatalog.Entry entry;

  /**
   * This model refused the output schema: some (Amazon Nova) refuse the option outright, and asking
   * again with it would only double every format request. Until the pod restarts.
   */
  private final AtomicBoolean refusesSchema = new AtomicBoolean();

  BedrockChat(ChatModel converse, LlmCatalog.Entry entry) {
    this.converse = converse;
    this.entry = entry;
  }

  @Override
  public ChatResponse call(Prompt prompt) {
    ChatOptions options = adapted(prompt.getOptions());
    try {
      return withoutReasoning(
          converse.call(new Prompt(withoutEmptyReplies(prompt.getInstructions()), options)));
    } catch (AwsServiceException refused) {
      if (!refusedTheSchema(refused, options)) {
        throw classified(refused);
      }
      refusesSchema.set(true);
      // Now without the schema, which this model cannot refuse a second time: once
      return call(prompt);
    } catch (SdkClientException unanswered) {
      // No answer at all: not connected, or the read timed out
      throw new TransientAiException(unanswered.getClass().getSimpleName());
    }
  }

  @Override
  public ChatOptions getOptions() {
    return converse.getOptions();
  }

  /**
   * The schema with {@code additionalProperties: false} at the end of every object: Claude on
   * Bedrock accepts a schema only so, and the answer format's sets it nowhere. Compact, so that
   * both runtimes send the same bytes.
   */
  static String closedSchema(String schema) {
    JsonNode root = JSON.readTree(schema);
    close(root);
    return JSON.writeValueAsString(root);
  }

  private static void close(JsonNode node) {
    node.values().forEach(BedrockChat::close);
    if (node instanceof ObjectNode object
        && object.path("type").isString()
        && "object".equals(object.path("type").stringValue())) {
      object.remove("additionalProperties");
      object.put("additionalProperties", false);
    }
  }

  /** The output schema closed, or none once this model has refused one. */
  private ChatOptions adapted(ChatOptions options) {
    if (!(options instanceof StructuredOutputChatOptions structured)
        || structured.getOutputSchema() == null) {
      return options;
    }
    return structured
        .mutate()
        .outputSchema(refusesSchema.get() ? null : closedSchema(structured.getOutputSchema()))
        .build();
  }

  /**
   * Converse refuses an assistant message without content, which an empty reply followed by the
   * push towards the tools puts in the conversation. Nothing is merged: it accepts two user
   * messages in a row.
   */
  private static List<Message> withoutEmptyReplies(List<Message> messages) {
    return messages.stream()
        .filter(message ->
            !(message instanceof AssistantMessage reply)
                || StringUtils.hasText(reply.getText())
                || reply.hasToolCalls())
        .toList();
  }

  /**
   * Reasoning is not the answer, and the conversation the loop sends back holds the model's text
   * and tool calls alone; the stop reason and the tokens stay.
   */
  private static ChatResponse withoutReasoning(ChatResponse response) {
    List<Generation> generations =
        response.getResults().stream()
            .map(generation ->
                new Generation(
                    AssistantMessage.builder()
                        .parts(
                            generation.getOutput().getParts().stream()
                                .filter(part -> !(part instanceof ReasoningPart))
                                .toList())
                        .properties(generation.getOutput().getMetadata())
                        .build(),
                    generation.getMetadata()))
            .toList();
    return new ChatResponse(generations, response.getMetadata());
  }

  private boolean refusedTheSchema(AwsServiceException refused, ChatOptions sent) {
    AwsErrorDetails details = refused.awsErrorDetails();
    return sent instanceof StructuredOutputChatOptions structured
        && structured.getOutputSchema() != null
        && "ValidationException".equals(code(refused))
        && details.errorMessage() != null
        && details.errorMessage().contains("outputConfig");
  }

  private RuntimeException classified(AwsServiceException refused) {
    String code = code(refused);
    if (CREDENTIALS.contains(code)) {
      return CatalogLlm.credentialsRefused(entry);
    }
    if ("AccessDeniedException".equals(code)) {
      return CatalogLlm.accessDenied(entry);
    }
    int status = refused.statusCode();
    String kind = code.isEmpty() ? "HTTP " + status : "HTTP " + status + " " + code;
    return status == 408 || status == 429 || status >= 500 || TRANSIENT.contains(code)
        ? new TransientAiException(kind)
        : new NonTransientAiException(kind);
  }

  /**
   * The AWS error code, empty without one. The SDK reads it as the other runtime does: {@code
   * x-amzn-ErrorType} up to its first {@code :}, otherwise the body's {@code __type} after its last
   * {@code #}.
   */
  private static String code(AwsServiceException refused) {
    AwsErrorDetails details = refused.awsErrorDetails();
    return details == null || details.errorCode() == null ? "" : details.errorCode();
  }
}
