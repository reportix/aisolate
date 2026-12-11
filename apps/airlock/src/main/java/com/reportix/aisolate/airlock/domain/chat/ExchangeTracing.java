package com.reportix.aisolate.airlock.domain.chat;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.plugins.HandlerCandidate;
import com.reportix.aisolate.sdk.Description;
import io.micrometer.common.KeyValue;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationFilter;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.ObservationView;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.handler.TracingObservationHandler;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.ai.model.observation.ModelObservationContext;

/**
 * The spans of one exchange, in plain words, so a trace reads the way the exchange ran: {@code
 * exchange <space>/<airlock>}, then {@code admission}, {@code borrowed tools} when the version
 * borrows, one span per handler, Spring AI's model and tool-call spans, {@code tool <name>} (a
 * borrowed one's tagged {@code aisolate.lender}) and one span per verifier. Each of these carries
 * the version as {@code aisolate.space}, {@code aisolate.airlock}, {@code aisolate.version} and
 * {@code aisolate.revision}; a connector's {@code token exchange} and {@code tool server list}
 * carry none of them, their outcome and counts alone: the request's root above them names the
 * version. A request to a gateway is rooted in {@code gateway <space>/<airlock>} instead, which
 * admission and the model calls inside it treat as an exchange's root. A request through the door
 * to a version's tools has the exchange's root, named {@code door <space>/<airlock>}, with {@code
 * admission} under it; one through the lending entry, {@code lending <space>/<airlock>}, tagged
 * {@code aisolate.borrower} as well; at a connector's, {@code token exchange}, {@code tool server
 * list} and a call's {@code tool <name>} under it. No span holds a prompt, an answer, a row, a
 * token or the user: the audit line, which names the trace, says who asked.
 *
 * <p>Observations, not a tracer: Spring AI's spans nest under the current observation, so ours have
 * to be observations for its model calls to land inside the exchange. Every attribute is high
 * cardinality, a span tag only; the observations are named {@code aisolate.trace.*}, and the pod
 * turns their meters off: the metrics are the audit trail's ({@code AuditLog}).
 */
public final class ExchangeTracing {

  static final String EXCHANGE = "aisolate.trace.exchange";
  static final String GATEWAY = "aisolate.trace.gateway";

  /** The roots a request to a version opens: an exchange's, or a gateway's. */
  private static final Set<String> ROOTS = Set.of(EXCHANGE, GATEWAY);

  static final String HANDLER_SPAN = "aisolate.trace.handler";

  public static final String SPACE = "aisolate.space";
  public static final String AIRLOCK = "aisolate.airlock";
  public static final String VERSION = "aisolate.version";
  public static final String REVISION = "aisolate.revision";
  static final String BORROWER = "aisolate.borrower";
  static final String LENDER = "aisolate.lender";
  static final String OUTCOME = "aisolate.outcome";
  static final String CLIENT = "aisolate.client";
  static final String ADMITTED = "aisolate.admitted";
  static final String REASON = "aisolate.reason";
  static final String HANDLER = "aisolate.handler";
  static final String STAGE = "aisolate.stage";
  static final String DATA_SOURCE = "aisolate.data_source";
  static final String PASSAGES = "aisolate.passages";
  static final String VERDICT = "aisolate.verdict";
  static final String TOOL = "aisolate.tool";
  static final String ROWS = "aisolate.rows";
  static final String FIGURES = "aisolate.figures.";

  static final String CONNECTOR_EXCHANGE = "aisolate.trace.connector.exchange";
  static final String CONNECTOR_LIST = "aisolate.trace.connector.list";
  static final String TOOL_SERVER = "aisolate.tool_server";
  static final String TOOLS_LISTED = "aisolate.tools.listed";
  static final String TOOLS_OFFERED = "aisolate.tools.offered";
  static final String PAGES = "aisolate.pages";

  static final String PRE_LLM = "pre_llm";
  static final String POST_LLM = "post_llm";

  /**
   * Spring AI's model-call meters, its token counter {@code gen_ai.client.token.usage} among them,
   * by {@code airlock} and {@code version}: low-cardinality tags read from the exchange or the
   * gateway request a call runs in, {@code none} outside one, since every series of a meter needs
   * the same tags. Applied before the meters are taken, when the call's observation stops.
   */
  public static final ObservationFilter MODEL_CALLS_BY_AIRLOCK =
      context -> {
        if (context instanceof ModelObservationContext<?, ?>) {
          Observation.ContextView exchange = findExchange(context);
          context.addLowCardinalityKeyValue(KeyValue.of("airlock", valueOf(exchange, AIRLOCK)));
          context.addLowCardinalityKeyValue(KeyValue.of("version", valueOf(exchange, VERSION)));
        }
        return context;
      };

  private final ObservationRegistry registry;

  public ExchangeTracing(ObservationRegistry registry) {
    this.registry = registry;
  }

  /** What Spring AI's chat client and tool calls observe through, so they nest in ours. */
  ObservationRegistry registry() {
    return registry;
  }

  /**
   * The root span of one request to a version, current while {@code body} runs; admission and the
   * exchange open their spans under it.
   */
  public <T, E extends Throwable> T exchange(
      String spaceId, String airlockId, String version, Observation.CheckedCallable<T, E> body)
      throws E {
    return root(EXCHANGE, "exchange", spaceId, airlockId, version, body);
  }

  /**
   * The root span of one request to a gateway, current while {@code body} runs, tagged as an
   * exchange's root is: admission describes it, and the model call inside it is counted by its
   * airlock and version.
   */
  public <T, E extends Throwable> T gateway(
      String spaceId, String airlockId, String version, Observation.CheckedCallable<T, E> body)
      throws E {
    return root(GATEWAY, "gateway", spaceId, airlockId, version, body);
  }

  /**
   * The root span of one request through the door to a version's tools: the same observation as an
   * exchange's, named {@code door <space>/<airlock>}, so admission and a call's {@code tool <name>}
   * nest under it as they do under a question, and the trace store tells the two apart by name.
   */
  public <T, E extends Throwable> T door(
      String spaceId, String airlockId, String version, Observation.CheckedCallable<T, E> body)
      throws E {
    return root(EXCHANGE, "door", spaceId, airlockId, version, body);
  }

  /**
   * The root span of one request at the lending entry: the exchange's observation, as the door's,
   * named {@code lending <space>/<airlock>} and tagged with the borrowing airlock. A proven pod's
   * trace context is taken, so it joins the borrowing exchange's trace.
   *
   * @param borrower the borrowing airlock's id, as the lending's entry names it
   */
  public <T, E extends Throwable> T lending(
      String spaceId,
      String airlockId,
      String version,
      String borrower,
      Observation.CheckedCallable<T, E> body)
      throws E {
    return rootNamed(EXCHANGE, "lending", spaceId, airlockId, version)
        .highCardinalityKeyValue(BORROWER, borrower)
        .observeChecked(body);
  }

  private <T, E extends Throwable> T root(
      String name,
      String spanName,
      String spaceId,
      String airlockId,
      String version,
      Observation.CheckedCallable<T, E> body)
      throws E {
    return rootNamed(name, spanName, spaceId, airlockId, version).observeChecked(body);
  }

  private Observation rootNamed(
      String name, String spanName, String spaceId, String airlockId, String version) {
    return Observation.createNotStarted(name, registry)
        .contextualName(spanName + " " + spaceId + "/" + airlockId)
        .highCardinalityKeyValue(SPACE, spaceId)
        .highCardinalityKeyValue(AIRLOCK, airlockId)
        .highCardinalityKeyValue(VERSION, version);
  }

  /** The {@code admission} span around {@code body}, which reports to it what it decided. */
  public <T> T admission(Function<Admission, T> body) {
    Observation exchange = currentExchange();
    Observation admission =
        Observation.createNotStarted("aisolate.trace.admission", registry)
            .contextualName("admission");
    return admission.observe(() -> body.apply(new Admission(exchange, admission)));
  }

  /** What admission tells its span and the exchange's root. */
  public static final class Admission {

    private final Observation exchange;
    private final Observation admission;

    private Admission(Observation exchange, Observation admission) {
      this.exchange = exchange;
      this.admission = admission;
    }

    /** The version asked and the calling client; never the user. */
    public void asked(AirlockDefinition airlock, String client) {
      describe(exchange, airlock);
      describe(admission, airlock);
      tag(exchange, CLIENT, client);
      tag(admission, ADMITTED, "true");
    }

    /**
     * {@code reason}: {@code role}, {@code client} or {@code tester}, or a gateway's {@code
     * on_behalf_of_*}, as on the audit line.
     */
    public void refused(String reason) {
      tag(admission, ADMITTED, "false");
      tag(admission, REASON, reason);
      tag(exchange, OUTCOME, "refused");
    }
  }

  /**
   * The exchange's outcome on its root, as the audit line names it, and how many of its figures are
   * sourced, computed, unsourced and mismatched: counts, never a value. A door's request has no
   * figures: null.
   */
  public void finished(String outcome, AuditEvent.Figures figures) {
    Observation root = currentExchange();
    tag(root, OUTCOME, outcome);
    if (figures != null) {
      tag(root, FIGURES + "sourced", figures.sourced());
      tag(root, FIGURES + "computed", figures.computed());
      tag(root, FIGURES + "unsourced", figures.unsourced());
      tag(root, FIGURES + "mismatch", figures.mismatch());
    }
  }

  /**
   * One handler's span, named by its {@link Description} or else its class; {@code body} may add
   * what it did to the span.
   */
  void handler(
      AirlockDefinition airlock,
      HandlerCandidate candidate,
      String stage,
      Consumer<Observation> body) {
    Observation span = start(HANDLER_SPAN, nameOf(candidate), airlock);
    tag(span, HANDLER, candidate.name());
    tag(span, STAGE, stage);
    span.observe(() -> body.accept(span));
  }

  /**
   * The {@code tool <name>} span around one tool call, the model's or the door's; the MCP call
   * inside it carries it on.
   */
  public <T> T tool(AirlockDefinition airlock, String toolName, Function<Observation, T> body) {
    return tool(airlock, toolName, null, body);
  }

  /**
   * The {@code tool <name>} span around one tool call; a borrowed one's is named by the documents'
   * name, {@code <airlock>/<tool>}, and tagged with its lending airlock, whose entry the call
   * carries the span on to, so the lending pod's spans join this trace.
   *
   * @param lender the lending airlock's id; null for an own tool, whose span names none
   */
  public <T> T tool(
      AirlockDefinition airlock, String toolName, String lender, Function<Observation, T> body) {
    Observation span = start("aisolate.trace.tool", "tool " + toolName, airlock);
    tag(span, TOOL, toolName);
    tag(span, LENDER, lender);
    return span.observe(() -> body.apply(span));
  }

  /**
   * The {@code borrowed tools} span around the lists of an exchange's lending airlocks, sent all at
   * once: each list carries it on, so each lending pod's spans join this trace under it.
   */
  public <T> T borrowedTools(AirlockDefinition airlock, Supplier<T> body) {
    return start("aisolate.trace.borrowed", "borrowed tools", airlock).observe(body);
  }

  /** How many rows a tool call returned, on its span: a count, never a row. */
  public static void rows(Observation span, int rows) {
    tag(span, ROWS, rows);
  }

  /**
   * The {@code token exchange} span around a connector's exchange of the person's token, or its
   * finding one kept: under the request's {@code lending <space>/<airlock>}, beside the list and
   * the call. It holds the outcome alone ({@link #outcome}), never a token or the secret.
   */
  public <T> T tokenExchange(Function<Observation, T> body) {
    Observation span =
        Observation.createNotStarted(CONNECTOR_EXCHANGE, registry).contextualName("token exchange");
    return span.observe(() -> body.apply(span));
  }

  /**
   * The {@code tool server list} span around a connector's asking its tool server for the tools, as
   * the person: its outcome ({@link #outcome}) and its counts ({@link #tools}), never a tool's
   * description or schema, which are the server's text.
   */
  public <T> T serverList(Function<Observation, T> body) {
    Observation span =
        Observation.createNotStarted(CONNECTOR_LIST, registry).contextualName("tool server list");
    return span.observe(() -> body.apply(span));
  }

  /**
   * How a connector's step ended, on its span: {@code kept} or {@code exchanged} for the exchange,
   * {@code listed} for the list, {@code answered} for the call, else the word its line records.
   */
  public static void outcome(Observation span, String word) {
    tag(span, OUTCOME, word);
  }

  /** How many passages a connector's call returned, on its span: a count, never a passage. */
  public static void passages(Observation span, int passages) {
    tag(span, PASSAGES, passages);
  }

  /**
   * What a connector's list came to, on its span: the tools its server listed, those offered of
   * them, and the pages read.
   */
  public static void tools(Observation span, int listed, int offered, int pages) {
    tag(span, TOOLS_LISTED, listed);
    tag(span, TOOLS_OFFERED, offered);
    tag(span, PAGES, pages);
  }

  /** The tool server a connector's call went to, by its id, on the call's span. */
  public static void toolServer(Observation span, String id) {
    tag(span, TOOL_SERVER, id);
  }

  /**
   * A handler opened one of the airlock's data sources: its span says which. Called from outside
   * the chat package, where the data sources are handed out.
   */
  public void readsDataSource(String id) {
    Observation current = registry.getCurrentObservation();
    if (current != null && HANDLER_SPAN.equals(current.getContext().getName())) {
      tag(current, DATA_SOURCE, id);
    }
  }

  /** The trace the current exchange belongs to; null when nothing traces it. */
  public String traceId() {
    Observation current = registry.getCurrentObservation();
    TracingObservationHandler.TracingContext tracing =
        current == null
            ? null
            : current.getContextView().get(TracingObservationHandler.TracingContext.class);
    Span span = tracing == null ? null : tracing.getSpan();
    String id = span == null ? null : span.context().traceId();
    return id == null || id.isBlank() ? null : id;
  }

  static void tag(Observation span, String key, Object value) {
    if (value != null) {
      span.highCardinalityKeyValue(key, String.valueOf(value));
    }
  }

  private Observation start(String name, String spanName, AirlockDefinition airlock) {
    Observation span = Observation.createNotStarted(name, registry).contextualName(spanName);
    describe(span, airlock);
    return span;
  }

  /**
   * The root, an exchange's or a gateway's, while it is current; nothing (a no-op) outside one, as
   * in unit tests.
   */
  private Observation currentExchange() {
    Observation current = registry.getCurrentObservation();
    return current != null && ROOTS.contains(current.getContext().getName())
        ? current
        : Observation.NOOP;
  }

  private static Observation.ContextView findExchange(Observation.ContextView context) {
    for (ObservationView parent = context.getParentObservation();
        parent != null;
        parent = parent.getContextView().getParentObservation()) {
      if (ROOTS.contains(parent.getContextView().getName())) {
        return parent.getContextView();
      }
    }
    return null;
  }

  private static String valueOf(Observation.ContextView exchange, String key) {
    KeyValue value = exchange == null ? null : exchange.getHighCardinalityKeyValue(key);
    return value == null ? "none" : value.getValue();
  }

  private static void describe(Observation span, AirlockDefinition airlock) {
    tag(span, SPACE, airlock.spaceId());
    tag(span, AIRLOCK, airlock.id());
    tag(span, VERSION, airlock.version());
    tag(span, REVISION, airlock.revision());
  }

  private static String nameOf(HandlerCandidate candidate) {
    String description = candidate.description();
    return description != null && !description.isBlank() ? description : candidate.name();
  }
}
