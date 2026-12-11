package com.reportix.aisolate.airlock.domain.chat.audit;

import com.reportix.aisolate.config.AuditText;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Objects;
import java.util.Set;
import java.util.function.IntFunction;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The audit trail: each line handed to the backend through the {@link AuditSink}, and, unless
 * {@code aisolate.audit.stdout} is off, also one JSON object per line on the logger {@code
 * aisolate.audit}, which the pod's logging configuration sends to stdout apart from its own log,
 * for a SIEM to collect. Without an ingest (a headless install) stdout is the only copy, so it is
 * always written.
 *
 * <p>A pod with an ingest seals, unless its install is a development one ({@code
 * platform.audit.text: clear}): every line it writes, wherever it goes, has its text sealed with
 * the asker's key ({@link AuditSeal}), which admission took through {@link #sealingKey}. Without
 * that key it writes nothing and counts the drop: a sealing pod never writes a clear line. A pod
 * that does not seal writes its lines with {@code "text":"clear"}, and asks for no key: a pod
 * without an ingest, which has no backend to have a key from, whatever the setting says, and a
 * development install's pod with one, to stdout, its buffer and the backend alike. Which of these
 * it is comes from its own configuration alone, never from a caller.
 *
 * <p>A gateway's lines ({@link GatewayLine}) go to the backend or are not written at all: a pod
 * without an ingest drops them and counts the drop. A sealing pod seals them, and their stdout copy
 * is {@link AuditSeal#digested}, the sealed line with each part's SHA-256 in place of its text,
 * since a line of a megabyte does not survive a log pipeline; the buffer, and so the backend, holds
 * the whole line. A development install's pod writes them in clear, as it writes every line: the
 * same line to stdout, its buffer and the backend, with no key.
 *
 * <p>The pod's metrics are counted from the same lines, written or dropped, so the two never
 * disagree: {@code aisolate.exchanges} by outcome (refusals included, the door's, the lending
 * entry's and a gateway's too), {@code aisolate.refusals} by reason, {@code aisolate.tool.calls} by
 * tool and the {@code aisolate.exchange.duration} timer, each by airlock and version; an exchange's
 * borrowed call counts in {@code aisolate.tool.calls} as any call, and once more in {@value
 * #BORROWING_CALLS}, by airlock, version, lender (the lending airlock's id), tool (its documents'
 * name) and outcome ({@code answered} or its error word), and each tool its line reports
 * unavailable in {@value #BORROWING_UNAVAILABLE} alone, by airlock, version, lender, tool and
 * reason; a call the door relayed counts in {@code aisolate.door.calls} alone, by airlock, version,
 * tool and outcome; a call the lending entry relayed counts in {@value #LENDING_CALLS} alone, by
 * airlock, version, borrower (the borrowing airlock's id), tool and outcome, and so does a call a
 * connector served, and one either refused once more in {@value #LENDING_REFUSALS}, by airlock,
 * version, borrower and reason; {@value #GATEWAY_REQUESTS} by airlock, version, the gateway's model
 * id and outcome, from each answer line. Every label comes from a closed set: the served version's
 * names, its tools (a borrowed one's name among them, and so the airlock it names), its models, the
 * airlocks it lends to, the enums; a refused call's tool is the caller's text, so it labels
 * nothing. Nor does a connector's call that failed before its tool server's list, at the exchange
 * or at the list itself, whose tool no one checked: its tool is {@value #UNNAMED}. Once listed,
 * which its entry's {@code description_hash} says, the tool is one the connector offered, of the
 * version's tools, and labels the count. {@code aisolate.audit.dropped} counts the lines not kept.
 */
@Slf4j
public class AuditLog {

  public static final String LOGGER = "aisolate.audit";

  /** The lines not kept: dropped here, or refused for good by the backend ({@link AuditSink}). */
  public static final String DROPPED = "aisolate.audit.dropped";

  /** A gateway's requests, counted from their answer lines. */
  public static final String GATEWAY_REQUESTS = "aisolate.gateway.requests";

  /** The calls the door relayed to the version's tools, one per {@code tool_call} line. */
  public static final String DOOR_CALLS = "aisolate.door.calls";

  /**
   * The calls the lending entry relayed to the version's tools, or a connector to its tool server,
   * one per {@code tool_call} line that names a borrower.
   */
  public static final String LENDING_CALLS = "aisolate.lending.calls";

  /** The calls the lending entry refused, one per {@code refusal} line that names a borrower. */
  public static final String LENDING_REFUSALS = "aisolate.lending.refusals";

  /** The label of a value the metrics cannot name: a connector's tool no list offered. */
  static final String UNNAMED = "none";

  /** The borrowed calls an exchange made, one per tool entry of its line that names a lender. */
  public static final String BORROWING_CALLS = "aisolate.borrowing.calls";

  /** The borrowed tools an exchange did not offer, one per entry of its line's unavailable. */
  public static final String BORROWING_UNAVAILABLE = "aisolate.borrowing.unavailable";

  private static final Logger TRAIL = LoggerFactory.getLogger(LOGGER);

  private static final SecureRandom RANDOM = new SecureRandom();

  /** Fresh bytes for every line key and every nonce. */
  private static final IntFunction<byte[]> FRESH =
      size -> {
        byte[] bytes = new byte[size];
        RANDOM.nextBytes(bytes);
        return bytes;
      };

  private final JsonMapper jsonMapper;
  private final MeterRegistry meters;
  private final AuditSink sink;
  private final boolean stdout;
  private final AuditKeys keys;
  private final boolean failClosed;
  private final boolean seals;

  /** stdout only: no ingest, so no keys, and clear lines whatever the install's setting. */
  public AuditLog(JsonMapper jsonMapper, MeterRegistry meters) {
    this(jsonMapper, meters, AuditSink.OFF, true, AuditKeys.OFF, true, AuditText.SEALED);
  }

  /**
   * @param keys the asker's keys, enabled exactly when the pod {@link #seals}
   * @param failClosed {@code platform.audit.failClosed}: when the key cannot be had, refuse the
   *     request (true) or answer it and drop its line (false)
   * @param text the install's {@code platform.audit.text}: with an ingest, SEALED seals every line
   *     and CLEAR writes it in clear; without one, every line is clear whatever it says
   * @throws IllegalArgumentException keys where the pod does not seal, or none where it does
   */
  public AuditLog(
      JsonMapper jsonMapper,
      MeterRegistry meters,
      AuditSink sink,
      boolean stdout,
      AuditKeys keys,
      boolean failClosed,
      AuditText text) {
    Objects.requireNonNull(text, "text");
    this.seals = sink.enabled() && text == AuditText.SEALED;
    // A pod with keys it will not seal with would ask the backend for them all the same, and one
    // that seals without them would drop every line
    if (keys.enabled() != seals) {
      throw new IllegalArgumentException(
          "keys go exactly with a pod that seals: an ingest and sealed text");
    }
    this.jsonMapper = jsonMapper;
    this.meters = meters;
    this.sink = sink;
    this.stdout = stdout || !sink.enabled();
    this.keys = keys;
    this.failClosed = failClosed;
    meters.gauge("aisolate.audit.buffered.bytes", sink, AuditSink::bufferedBytes);
  }

  /** Whether every line is sealed: an ingest, and the install's text sealed. */
  public boolean seals() {
    return seals;
  }

  /**
   * Whether this pod hands its lines to a backend: false in a headless install, where a gateway
   * answers nobody, since its lines go to the backend or nowhere.
   */
  public boolean hasIngest() {
    return sink.enabled();
  }

  /**
   * Whether that line holds what it carries: built and written in clear as {@link #record} writes
   * one, on any pod, nothing written, sent or counted. A sealed line opens to its clear form, so a
   * line that could not be written in clear, its arguments nested deeper than Jackson writes, is no
   * record on any pod; a caller that must not act without its record asks before it acts.
   */
  public boolean holds(ConnectorCallLine line) {
    try {
      jsonMapper.writeValueAsString(AuditSeal.clear(jsonMapper.valueToTree(line)));
      return true;
    } catch (RuntimeException unwritable) {
      // The type alone, so an operator sees why calls are refused: its message could quote what
      // the line holds
      log.warn(
          "a call's line for {}/{} cannot be written ({}): the call is refused",
          line.space(),
          line.airlock(),
          unwritable.getClass().getSimpleName());
      return false;
    }
  }

  /** Whether a new question may be admitted: false while the sink fails closed on a full buffer. */
  public boolean accepting() {
    return sink.accepting();
  }

  /**
   * Null when this pod does not seal, without asking the backend, and when the key cannot be had
   * and the pod does not fail closed. AuditKeyUnavailableException when it does.
   *
   * @param subject the token's {@code sub}: the person the line is sealed for
   */
  public SealingKey sealingKey(String space, String airlock, String version, String subject) {
    if (!seals) return null;
    try {
      return keys.keyOf(space, airlock, version, subject);
    } catch (AuditKeyUnavailableException unavailable) {
      // Names the version, never the person
      log.warn(
          "no audit key for an asker of {}/{}/{} ({}): {}",
          space,
          airlock,
          version,
          unavailable.getMessage(),
          failClosed ? "the request is refused" : "its line will be dropped");
      if (failClosed) throw unavailable;
      return null;
    }
  }

  /**
   * A sealing pod: sealed with the key; without one, nothing is written and aisolate.audit.dropped
   * counts it. Any other pod: the clear line.
   *
   * <p>Never throws: the exchange is over, and a line that cannot be written must not undo it. A
   * line that cannot be built or sealed is dropped and counted like one without a key, never
   * written in clear instead.
   *
   * @param key the key admission took for the asker; ignored by a pod that does not seal
   */
  public void record(AuditEvent event, SealingKey key) {
    write(event, event.space(), event.airlock(), key);
    count(event);
  }

  /**
   * A call the door or the lending entry relayed: sealed or clear, written or dropped and counted,
   * exactly as {@link #record(AuditEvent, SealingKey)} writes an exchange's line; counted once, in
   * {@value #DOOR_CALLS}, or in {@value #LENDING_CALLS} when it names a borrower. Never throws.
   */
  public void record(ToolCallLine line, SealingKey key) {
    write(line, line.space(), line.airlock(), key);
    count(line);
  }

  /**
   * A call a connector served: sealed or clear, written or dropped and counted, exactly as a lent
   * call's line is ({@link #record(ToolCallLine, SealingKey)}), and counted as one in {@value
   * #LENDING_CALLS}: its borrower sees a lent tool, whoever answers it. Its tool labels the count
   * only once its tool server's list offered it; before, the name is the caller's text and the
   * label {@value #UNNAMED}, the line alone keeping what was asked. Never throws.
   */
  public void record(ConnectorCallLine line, SealingKey key) {
    write(line, line.space(), line.airlock(), key);
    ConnectorCallLine.Tool call = line.tools().getFirst();
    countLent(
        line.airlock(),
        line.version(),
        line.borrower(),
        call.descriptionHash() == null ? UNNAMED : call.name(),
        line.outcome());
  }

  /**
   * The one writer of every kind of an airlock's line, an exchange's, a refusal's, a door's call
   * and a connector's, so no kind is sealed, written or dropped otherwise: each is sealed or clear
   * by {@link #seals} alone, so a door's line is clear exactly where an exchange's is, and never on
   * a sealing pod. A gateway's two lines have their own writer, below, for their digested stdout
   * copy.
   */
  private void write(Record line, String space, String airlock, SealingKey key) {
    try {
      if (seals && key == null) {
        drop(space, airlock, "no audit key for its asker");
      } else {
        ObjectNode built = jsonMapper.valueToTree(line);
        stripRowValues(built.path("grounding"));
        ObjectNode written = seals ? AuditSeal.seal(built, key, FRESH) : AuditSeal.clear(built);
        String text = jsonMapper.writeValueAsString(written);
        if (stdout) TRAIL.info(text);
        if (!sink.offer(text)) drop(space, airlock, "the buffer is full");
      }
    } catch (RuntimeException unwritable) {
      // The type alone: a message could quote what was said
      drop(
          space,
          airlock,
          "it could not be written (" + unwritable.getClass().getSimpleName() + ")");
    }
  }

  /**
   * A gateway's request line, written before its model is called. A sealing pod seals it with the
   * person's key into the buffer, and prints its {@link AuditSeal#digested} copy on stdout; a
   * development install's pod writes it in clear, the same line to both. Without an ingest, in a
   * sealing pod without the key, or when it cannot be written, nothing is written and
   * aisolate.audit.dropped counts it. A line the buffer did not keep is printed only when the pod
   * does not fail closed: failing closed, its request is refused and reaches no model, and no
   * request line may say otherwise.
   *
   * <p>Never throws: the caller decides on the answer alone.
   *
   * @param key the person's key, which the line is sealed for; ignored by a pod that does not seal
   * @return true when the line is in the buffer, which the gateway needs before it calls the model
   */
  public boolean record(GatewayLine.Request line, SealingKey key) {
    return write(line, key, !failClosed);
  }

  /**
   * A gateway's answer line, written when its call ends: as {@link #record(GatewayLine.Request,
   * SealingKey)}, but printed whether or not the buffer kept it, since its request did reach the
   * model. Counted in {@value #GATEWAY_REQUESTS}, written or dropped.
   *
   * <p>Never throws: the call is over, and a line that cannot be written must not undo it.
   */
  public void record(GatewayLine.Answer line, SealingKey key) {
    write(line, key, true);
    meters
        .counter(
            GATEWAY_REQUESTS,
            "airlock",
            line.airlock(),
            "version",
            line.version(),
            "model",
            line.model().id(),
            "outcome",
            line.outcome().json())
        .increment();
  }

  /** The two gateway lines' one way into the trail; true when the buffer kept the line. */
  private boolean write(GatewayLine line, SealingKey key, boolean printWhenNotKept) {
    try {
      if (!sink.enabled()) {
        drop(line.space(), line.airlock(), "a gateway's line goes to the backend or nowhere");
        return false;
      }
      if (seals && key == null) {
        drop(line.space(), line.airlock(), "no audit key for its person");
        return false;
      }
      ObjectNode built = jsonMapper.valueToTree(line);
      String stored;
      String printed;
      if (seals) {
        ObjectNode sealed = AuditSeal.seal(built, key, FRESH);
        stored = jsonMapper.writeValueAsString(sealed);
        // Made before anything is written, so a copy that cannot be made leaves nothing behind
        printed = stdout ? jsonMapper.writeValueAsString(AuditSeal.digested(sealed)) : null;
      } else {
        // A development install's, as its exchanges' lines are: one clear line everywhere
        stored = jsonMapper.writeValueAsString(AuditSeal.clear(built));
        printed = stdout ? stored : null;
      }
      boolean kept = sink.offer(stored);
      if (!kept) drop(line.space(), line.airlock(), "the buffer did not keep it");
      if (printed != null && (kept || printWhenNotKept)) TRAIL.info(printed);
      return kept;
    } catch (RuntimeException unwritable) {
      // The type alone: a message could quote what was asked
      drop(
          line.space(),
          line.airlock(),
          "it could not be written (" + unwritable.getClass().getSimpleName() + ")");
      return false;
    }
  }

  /**
   * By the borrowing airlock, each of the lending's own, and the lent tool, of the version's tools
   * or of those its connector lends.
   */
  private void countLent(
      String airlock, String version, Borrower borrower, String tool, AuditEvent.Outcome outcome) {
    meters
        .counter(
            LENDING_CALLS,
            "airlock",
            airlock,
            "version",
            version,
            "borrower",
            borrower.airlock(),
            "tool",
            tool,
            "outcome",
            outcome.json())
        .increment();
  }

  /** The pod's own log, not the trail: names the request, never what was said. */
  private void drop(String space, String airlock, String why) {
    meters.counter(DROPPED).increment();
    log.error("audit line for {}/{} dropped: {}", space, airlock, why);
  }

  /** What a cell held stays with the rows: the grounding keeps where each figure came from. */
  private static final Set<String> ROW_VALUES = Set.of("value", "subject", "period", "unit");

  private static void stripRowValues(JsonNode node) {
    if (node instanceof ObjectNode object) ROW_VALUES.forEach(object::remove);
    for (JsonNode child : node) stripRowValues(child);
  }

  private void count(AuditEvent event) {
    String airlock = event.airlock();
    String version = event.version();
    meters
        .counter(
            "aisolate.exchanges",
            "airlock",
            airlock,
            "version",
            version,
            "outcome",
            event.outcome().json())
        .increment();
    if (event.event() == AuditEvent.Event.REFUSAL) {
      meters
          .counter(
              "aisolate.refusals", "airlock", airlock, "version", version, "reason", event.reason())
          .increment();
      // Never by the tool the refused call named: that is the caller's text, no closed set
      if (event.borrower() != null) {
        meters
            .counter(
                LENDING_REFUSALS,
                "airlock",
                airlock,
                "version",
                version,
                "borrower",
                event.borrower().airlock(),
                "reason",
                event.reason())
            .increment();
      }
      return;
    }
    event
        .tools()
        .forEach(tool -> {
          meters
              .counter(
                  "aisolate.tool.calls",
                  "airlock",
                  airlock,
                  "version",
                  version,
                  "tool",
                  tool.name())
              .increment();
          if (tool.lender() != null) countBorrowed(airlock, version, tool);
        });
    if (event.unavailable() != null) {
      event.unavailable().forEach(tool -> countUnavailable(airlock, version, tool));
    }
    Timer.builder("aisolate.exchange.duration")
        .tags("airlock", airlock, "version", version)
        .publishPercentileHistogram()
        .register(meters)
        .record(Duration.ofMillis(event.durationMs()));
  }

  /**
   * By the lending airlock and the tool's documents' name, each of the version's own {@code
   * spec.tools}; a call that failed by its error word, of the words a borrowed call fails with.
   */
  private void countBorrowed(String airlock, String version, AuditEvent.Tool call) {
    meters
        .counter(
            BORROWING_CALLS,
            "airlock",
            airlock,
            "version",
            version,
            "lender",
            call.lender().airlock(),
            "tool",
            call.name(),
            "outcome",
            call.error() == null ? AuditEvent.Outcome.ANSWERED.json() : call.error())
        .increment();
  }

  /**
   * By the airlock the tool's name says lends it, which {@code borrowed.json} need not name, since
   * a tool not lent is one of these: the name is of the version's {@code spec.tools} all the same.
   */
  private void countUnavailable(String airlock, String version, Unavailable tool) {
    meters
        .counter(
            BORROWING_UNAVAILABLE,
            "airlock",
            airlock,
            "version",
            version,
            "lender",
            tool.lendingAirlock(),
            "tool",
            tool.name(),
            "reason",
            tool.error())
        .increment();
  }

  /**
   * By the version's tool: neither the door nor the lending entry relays a call to a tool the
   * version does not serve. A lent call counts in {@value #LENDING_CALLS}, by its borrowing airlock
   * as well, and never in {@value #DOOR_CALLS}, which counts the door's calls alone.
   */
  private void count(ToolCallLine line) {
    String tool = line.tools().getFirst().name();
    if (line.borrower() != null) {
      countLent(line.airlock(), line.version(), line.borrower(), tool, line.outcome());
      return;
    }
    meters
        .counter(
            DOOR_CALLS,
            "airlock",
            line.airlock(),
            "version",
            line.version(),
            "tool",
            tool,
            "outcome",
            line.outcome().json())
        .increment();
  }
}
