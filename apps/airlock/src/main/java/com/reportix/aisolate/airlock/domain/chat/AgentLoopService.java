package com.reportix.aisolate.airlock.domain.chat;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.RequestFormat;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import com.reportix.aisolate.plugins.HandlerCandidate;
import com.reportix.aisolate.sdk.AIsolateManager;
import com.reportix.aisolate.sdk.Conversation;
import com.reportix.aisolate.sdk.LlmException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.StructuredOutputChatOptions;
import org.springframework.ai.model.tool.ToolCallLimitBehavior;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.core.retry.RetryException;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

/**
 * AIsolate's side of one chat exchange: which model answers, the one push towards the tools, the
 * exchange's budget and gate 6. Spring AI's tool-calling advisor runs the model-and-tool loop
 * itself; only what is AIsolate's own lives here.
 *
 * <p>Who sees what:
 *
 * <ul>
 *   <li><b>The model</b> sees the platform preamble, the airlock's system prompt, the context and
 *       passages the developer's handlers added, the user's message, the schemas of the airlock's
 *       tools and of the tools lent to it, and the rows the tool server and the lending airlocks
 *       returned. AIsolate itself adds no token, subject, e-mail or role.
 *   <li><b>The tool server</b> sees every {@code tools/list} and {@code tools/call}, each carrying
 *       the user's bearer token. The MCP client reads that token from the request's security
 *       context at the call site; nothing in this package carries, names or can read it, and
 *       architecture tests keep both Spring Security and the infrastructure package out of here.
 *   <li><b>Each lending airlock</b> of a tool the version borrows sees one {@code tools/list} per
 *       exchange and each call of its tools, carrying the user's bearer token, the lending's secret
 *       and the version's label; {@link Lenders} reads the token at the call site, as the MCP
 *       client does. Nothing of the version is sent to a lending airlock that lends none of the
 *       tools it lists.
 *   <li><b>The browser</b> sees {@link ChatEvent}s as they happen: {@code tool_call}, {@code
 *       evidence} without rows, then {@code answer_chunk}, {@code verification} when a verifier
 *       ran, and {@code done}, or {@code error}. The tool events arrive while the exchange is still
 *       running, because the framework executes tools on this same thread.
 * </ul>
 */
@Slf4j
@RequiredArgsConstructor
public class AgentLoopService {

  /**
   * Tool calls one exchange may make. This is what bounds the loop: the framework asks the model
   * again only while it keeps requesting tools, so capping the calls caps the rounds at one more
   * than this. Exceeding it ends the tool use: the model is asked once more, with no tool to call,
   * to answer from what the tools returned.
   */
  static final int MAX_TOOL_CALLS_PER_EXCHANGE = 3;

  /** The one provider client Spring AI built, for {@code provider}; null without one. */
  private final ChatModel chatModel;

  /**
   * {@code spring.ai.model.chat}: the provider id an airlock names to run on {@link #chatModel}.
   */
  private final String provider;

  private final McpToolClient toolServer;

  /** The lending entries the version borrows from, asked in each exchange that borrows. */
  private final Lenders lenders;

  private final HandlerCatalog handlerCatalog;
  private final JsonMapper jsonMapper;
  private final Duration exchangeMaxDuration;
  private final ExchangeTracing tracing;
  private final AuditLog auditLog;

  /**
   * Runs one exchange to completion and streams its events to {@code eventSink}. The response is
   * already committed when this runs, so a failure here can only become an {@code error} event;
   * nothing is thrown to the caller, but for an {@link OpenConversation} that breaks its contract:
   * a bug, thrown where it shows. A view that is null or throws is thrown after the {@code error}
   * event and the audit line; a {@code requested()} that throws is thrown before any event or line,
   * since the line would name the conversation it cannot read.
   *
   * @param airlock the airlock the user talks to; {@link
   *     com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService} has already checked
   *     that the user holds one of its space's roles or its airlock's own, and the user's client
   *     one of its airlock's callers
   * @param userMessage the question as the user typed it
   * @param manager what the developer's handlers may know about this exchange; built outside this
   *     package, so the runtime never touches identity itself
   * @param client the OAuth client the token was issued to ({@code azp}), for the audit line only;
   *     the handlers are never told
   * @param sealingKey the asker's key admission took, which the exchange's audit line is sealed
   *     with; never asked again here, so the line is sealed and kept whatever happens to the cache
   *     or the backend while the exchange runs. Null on a pod that does not seal, and on one whose
   *     key could not be had without failing closed: the line is then dropped and counted
   * @param conversation the person's conversation as the pod opened it: the handlers read its view,
   *     the audit line names the id the request named, and an answered exchange is recorded in it
   * @param format how the request came, which the audit line names: {@link RequestFormat#CHAT} for
   *     the chat endpoint, whose line carries neither of its fields
   * @return what the audit line says of the model the exchange used, its tokens among it, for a
   *     caller that hands them on; the same object the line was written from
   */
  public AuditEvent.Model answerUserMessage(
      AirlockDefinition airlock,
      String userMessage,
      AIsolateManager manager,
      String client,
      SealingKey sealingKey,
      OpenConversation conversation,
      RequestFormat format,
      Consumer<ChatEvent> eventSink) {
    Instant started = Instant.now();
    ExchangeAudit audit =
        new ExchangeAudit(
            airlock,
            manager.principal().email() != null
                ? manager.principal().email()
                : manager.principal().sub(),
            client,
            format,
            conversation.requested(),
            userMessage);
    // What the caller was handed, which the conversation records as a JSON caller is sent it
    List<ChatEvent> handed = new ArrayList<>();
    Consumer<ChatEvent> watched =
        event -> {
          audit.accept(event);
          handed.add(event);
          eventSink.accept(event);
        };
    AuditEvent line;
    try {
      // Outside runExchange's catch, so a seam that breaks its contract is thrown at its cause and
      // not turned into the exchange's own failure; inside this try, so the line is still written.
      Conversation view;
      try {
        view = Objects.requireNonNull(conversation.view(), "OpenConversation.view() returned null");
      } catch (RuntimeException broken) {
        // The stream is committed: its client gets an end before the bug is thrown.
        watched.accept(ChatEvent.Error.COULD_NOT_COMPLETE);
        throw broken;
      }
      runExchange(airlock, userMessage, manager, view, audit, started, watched);
    } finally {
      // The one place every outcome passes: streamed or collected, answered or failed.
      line =
          audit.toEvent(
              started, Duration.between(started, Instant.now()).toMillis(), tracing.traceId());
      tracing.finished(line.outcome().json(), line.figures());
      auditLog.record(line, sealingKey);
      // I don't know is an answer the person got; after an error they ask again, and the question
      // that failed is no earlier question.
      if (line.outcome() == AuditEvent.Outcome.ANSWERED
          || line.outcome() == AuditEvent.Outcome.DONT_KNOW) {
        record(airlock, conversation, line, handed);
      }
    }
    return line.model();
  }

  /**
   * The chat endpoint's exchange: {@link #answerUserMessage(AirlockDefinition, String,
   * AIsolateManager, String, SealingKey, OpenConversation, RequestFormat, Consumer)} with {@link
   * RequestFormat#CHAT}.
   */
  public void answerUserMessage(
      AirlockDefinition airlock,
      String userMessage,
      AIsolateManager manager,
      String client,
      SealingKey sealingKey,
      OpenConversation conversation,
      Consumer<ChatEvent> eventSink) {
    answerUserMessage(
        airlock,
        userMessage,
        manager,
        client,
        sealingKey,
        conversation,
        RequestFormat.CHAT,
        eventSink);
  }

  /**
   * The exchange goes into the conversation with the line's own instant and trace, so the two can
   * be matched, and with its answer document. Also when the line was dropped (a pod that does not
   * fail closed and could not have the asker's key): the person was answered, so their next
   * question recalls this one. Whatever goes wrong here, the person already has the answer: a
   * conversation that misses one exchange is the lesser harm.
   */
  private void record(
      AirlockDefinition airlock,
      OpenConversation conversation,
      AuditEvent line,
      List<ChatEvent> events) {
    try {
      conversation.record(
          line.ts(), line.traceId(), line.question(), document(airlock, events, line.traceId()));
    } catch (RuntimeException failed) {
      // The type alone: a message could quote the question or name the conversation.
      log.warn(
          "conversation exchange not recorded for {}/{}: {}",
          airlock.spaceId(),
          airlock.id(),
          failed.getClass().getSimpleName());
    }
  }

  /**
   * The JSON answer document {@link #collectAnswer} answers, from the same events and with the same
   * trace, in the very bytes a caller asking for JSON is sent: written with the mapper Spring MVC
   * writes that answer with, to bytes as it writes them. A String writer would differ on a lone
   * surrogate in the model's text, which it keeps and the bytes escape. Null when it cannot be
   * written: the question is kept all the same.
   */
  private String document(AirlockDefinition airlock, List<ChatEvent> events, String traceId) {
    try {
      return new String(
          jsonMapper.writeValueAsBytes(ChatAnswer.from(events, airlock.revision(), traceId)),
          StandardCharsets.UTF_8);
    } catch (RuntimeException unwritable) {
      // The type alone: a message could quote the answer.
      log.warn(
          "conversation answer not kept for {}/{}: {}",
          airlock.spaceId(),
          airlock.id(),
          unwritable.getClass().getSimpleName());
      return null;
    }
  }

  private void runExchange(
      AirlockDefinition airlock,
      String userMessage,
      AIsolateManager manager,
      Conversation conversation,
      ExchangeAudit audit,
      Instant started,
      Consumer<ChatEvent> eventSink) {
    // Limit: one provider client; a map by provider id once a second provider exists.
    ChatModel chatModel =
        this.chatModel != null && provider.equals(airlock.model())
            ? audit.meter(this.chatModel)
            : null;
    if (chatModel == null) {
      // Fail closed: an exchange never quietly runs on a model the airlock did not name.
      eventSink.accept(ChatEvent.Error.NO_MODEL_ENDPOINT);
      return;
    }
    // Before the handlers: a slow first load of a jar set spends the budget too.
    Instant deadline = Instant.now().plus(exchangeMaxDuration);
    Handlers handlers;
    try {
      handlers = handlerCatalog.resolveHandlers(airlock);
    } catch (RuntimeException failed) {
      // Fail closed: an airlock whose jar is broken answers nothing rather than something else.
      // Message only: the catalog logged the stack trace when the load failed.
      log.warn(
          "handlers of {}/{} could not be loaded: {}",
          airlock.spaceId(),
          airlock.id(),
          failed.getMessage());
      eventSink.accept(ChatEvent.Error.COULD_NOT_COMPLETE);
      return;
    }
    // The pod's log is the operator's view of an exchange: what ran, never what was said.
    log.info(
        "exchange_start airlock={}/{} revision={} tools={} data_sources={}",
        airlock.spaceId(),
        airlock.id(),
        airlock.revision(),
        airlock.tools(),
        airlock.dataSources());
    log.info(
        "handlers_resolved airlock={}/{} context_prep={} memory={} verifier={}",
        airlock.spaceId(),
        airlock.id(),
        listNames(handlers.contextPreparations()),
        listNames(handlers.memories()),
        listNames(handlers.verifiers()));
    ChatExchange exchange =
        new ChatExchange(
            airlock, conversation, toolServer, lenders, jsonMapper, eventSink, deadline, tracing);
    try {
      ChatClient chatClient = buildChatClient(chatModel, exchange);
      ChatResponse reply = ask(chatClient, exchange, exchange.open(userMessage, handlers, manager));
      if (exchange.answeredWithoutTools()) {
        reply = ask(chatClient, exchange, exchange.nudgeTowardsTools(extractText(reply)));
      }
      if (ranOutOfToolCalls(reply)) {
        // The last round: no tool callbacks, so the model can only answer.
        reply = chatClient.prompt().messages(exchange.answerFromEvidence()).call().chatResponse();
      }
      if (ranOutOfToolCalls(reply)) {
        exchange.giveUp();
      } else {
        exchange.answer(
            exchange.ground(
                extractText(reply), messages -> askInFormat(chatClient, chatModel, messages)),
            handlers,
            manager);
      }
      log.info(
          "exchange_done airlock={}/{} ms={}",
          airlock.spaceId(),
          airlock.id(),
          Duration.between(started, Instant.now()).toMillis());
    } catch (ExchangeDeadlineExceededException spent) {
      audit.failedWith("deadline");
      exchange.giveUp();
    } catch (RuntimeException failed) {
      // The model server is the one dependency the user can act on: say so, the way a hosted
      // assistant does. Anything else is ours, and the stream is already open, so it can only be
      // a generic error event with the cause in the log.
      if (modelServerFailed(failed)) {
        log.warn("model endpoint {} failed with {}", airlock.model(), failureName(failed));
        eventSink.accept(ChatEvent.Error.MODEL_UNAVAILABLE);
        return;
      }
      log.error(
          "exchange failed for {}/{}: {}",
          airlock.spaceId(),
          airlock.id(),
          withoutMessages(failed));
      exchange.giveUp();
    } catch (Error fatal) {
      // The stream is committed: its client gets an end before the JVM's own handling.
      exchange.giveUp();
      throw fatal;
    }
  }

  /**
   * The same exchange for a caller that does not stream: the events collected into one {@link
   * ChatAnswer}.
   *
   * @throws ExchangeFailedException the exchange ended in an {@code error} event
   */
  public ChatAnswer collectAnswer(
      AirlockDefinition airlock,
      String userMessage,
      AIsolateManager manager,
      String client,
      SealingKey sealingKey,
      OpenConversation conversation) {
    List<ChatEvent> events = new ArrayList<>();
    answerUserMessage(airlock, userMessage, manager, client, sealingKey, conversation, events::add);
    return ChatAnswer.from(events, airlock.revision(), tracing.traceId());
  }

  /**
   * The model behind a tool-calling manager of this exchange alone, so that resolving an unknown
   * name to a refusal is true of this exchange and not of every other tool caller in the Spring
   * context, and so the resolver can tell the exchange that the model did reach for a tool.
   */
  private ChatClient buildChatClient(ChatModel chatModel, ChatExchange exchange) {
    ToolCallingManager toolCalling =
        ToolCallingManager.builder()
            .observationRegistry(tracing.registry())
            .toolCallbackResolver(exchange::resolveUnknownTool)
            .resolutionFallbackEnabled(true)
            .maxTotalToolCalls(MAX_TOOL_CALLS_PER_EXCHANGE)
            .onLimitExceeded(ToolCallLimitBehavior.THROW)
            .build();
    // null, null: the default observation conventions. This overload is the one that replaces the
    // framework's default ToolCallingAdvisor with ours.
    return ChatClient.builder(
            chatModel,
            tracing.registry(),
            null,
            null,
            ToolCallingAdvisor.builder().toolCallingManager(toolCalling))
        .build();
  }

  /**
   * Whether the provider client could not get an answer out of the model server: refused, timed
   * out, unreachable, or out of retries. The message is never read, only the type: a provider
   * exception quotes the response body, which from round two holds evidence rows.
   */
  private static boolean modelServerFailed(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof RestClientException
          || cause instanceof TransientAiException
          || cause instanceof NonTransientAiException
          || cause instanceof RetryException
          // A main LLM whose model cannot chat, or whose key, credentials or access were refused
          || cause instanceof LlmException) {
        return true;
      }
    }
    return false;
  }

  /**
   * What the pod's log says of the model server's failure: an {@link LlmException}'s plain
   * sentence, which holds no data and tells the operator what to fix (the credentials refused, the
   * access denied); otherwise the type alone, for the reason {@link #modelServerFailed} gives.
   */
  private static String failureName(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof LlmException plain) {
        return plain.getMessage();
      }
    }
    return failure.getClass().getSimpleName();
  }

  /**
   * An unexpected failure as the pod's log shows it: the type of the exception and of each cause,
   * each with its frames, laid out as a stack trace is, and no message. A message can quote what
   * the failing code was handling, the question or the answer among it, and the pod's stdout is the
   * SIEM's too, whether or not the pod seals.
   */
  private static String withoutMessages(Throwable failure) {
    String newLine = System.lineSeparator();
    StringBuilder trace = new StringBuilder();
    StackTraceElement[] enclosing = new StackTraceElement[0];
    // A chain that loops back on itself is printed once round
    Set<Throwable> printed = Collections.newSetFromMap(new IdentityHashMap<>());
    for (Throwable cause = failure; cause != null && printed.add(cause); cause = cause.getCause()) {
      if (cause != failure) trace.append(newLine).append("Caused by: ");
      trace.append(cause.getClass().getName());
      StackTraceElement[] frames = cause.getStackTrace();
      int inCommon = framesInCommon(frames, enclosing);
      for (int i = 0; i < frames.length - inCommon; i++) {
        trace.append(newLine).append("\tat ").append(frames[i]);
      }
      if (inCommon > 0) trace.append(newLine).append("\t... ").append(inCommon).append(" more");
      enclosing = frames;
    }
    return trace.toString();
  }

  /** The frames a cause shares with the exception it caused, counted from the bottom. */
  private static int framesInCommon(StackTraceElement[] frames, StackTraceElement[] enclosing) {
    int inCommon = 0;
    for (int m = frames.length - 1, n = enclosing.length - 1;
        m >= 0 && n >= 0 && frames[m].equals(enclosing[n]);
        m--, n--) {
      inCommon++;
    }
    return inCommon;
  }

  private static ChatResponse ask(
      ChatClient chatClient, ChatExchange exchange, List<Message> messages) {
    return chatClient
        .prompt()
        .messages(messages)
        .tools(exchange.listToolCallbacks())
        // call(), not stream(): the tool callbacks must run on this thread, where the MCP client
        // reads the user's security context (see McpSyncToolClient).
        .call()
        .chatResponse();
  }

  /**
   * The final turn: no tools, the answer constrained to the answer format's JSON schema where the
   * provider has structured output (Ollama's {@code format}); elsewhere it is asked for in words
   * alone and parsed all the same.
   */
  private static String askInFormat(
      ChatClient chatClient, ChatModel chatModel, List<Message> messages) {
    ChatClient.ChatClientRequestSpec request = chatClient.prompt().messages(messages);
    if (chatModel.getOptions() instanceof StructuredOutputChatOptions structured) {
      request = request.options(structured.mutate().outputSchema(AnswerFormat.SCHEMA));
    }
    return extractText(request.call().chatResponse());
  }

  /**
   * The model kept asking for tools until the exchange's budget of them was gone. The advisor turns
   * the manager's {@link ToolCallLimitExceededException} into this finish reason itself.
   */
  private static boolean ranOutOfToolCalls(ChatResponse reply) {
    Generation result = reply == null ? null : reply.getResult();
    return result != null
        && ToolCallLimitExceededException.FINISH_REASON.equals(
            result.getMetadata().getFinishReason());
  }

  private static String extractText(ChatResponse reply) {
    Generation result = reply == null ? null : reply.getResult();
    return result == null ? "" : result.getOutput().getText();
  }

  private static List<String> listNames(List<HandlerCandidate> candidates) {
    return candidates.stream().map(HandlerCandidate::name).toList();
  }
}
