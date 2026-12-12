package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.airlock.domain.chat.Lenders;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient.ToolSpec;
import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.config.Borrowed;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * Stands in for the lending entries a version borrows from: borrowed.json as a test sets it, each
 * lending airlock's list and each lent tool's answer, every read, list and call recorded. It lends
 * nothing until a test says so, as a pod with no borrowed.json. Thread-safe, as {@link
 * FakeToolClient} is.
 */
public final class FakeLenders implements Lenders {

  /** hr-acme/hr-contracts/v2, lending {@code read_headcount} and {@code read_salaries}. */
  public static final Borrowed.Entry HR_CONTRACTS =
      entry(
          "hr-acme",
          "hr-contracts",
          "v2",
          Borrowed.AIRLOCK,
          "#01",
          List.of("read_headcount", "read_salaries"));

  /** finance/budget/v3, lending {@code read_budget}. */
  public static final Borrowed.Entry BUDGET =
      entry("finance", "budget", "v3", Borrowed.AIRLOCK, "#02", List.of("read_budget"));

  /**
   * records/archive/v1, a connector lending {@code search_minutes}: its rows are an outside tool
   * server's, as borrowed.json says.
   */
  public static final Borrowed.Entry ARCHIVE =
      entry("records", "archive", "v1", Borrowed.CONNECTOR, "#03", List.of("search_minutes"));

  /** One tools/list as the lending entries would receive it: the lendings asked together. */
  public record ListRequest(
      List<Borrowed.Entry> lendings, String borrowingVersion, Duration budget) {}

  /** One tools/call as its lending entry would receive it. */
  public record Call(
      String lendingAirlock,
      String tool,
      Map<String, Object> arguments,
      String borrowingVersion,
      Duration timeout) {}

  private volatile Borrowed borrowed = Borrowed.NOTHING;

  /** Each lending airlock's list, when a test sets one; else the tools {@link #tool} gave it. */
  private final Map<String, Lenders.Listing> listings = new ConcurrentHashMap<>();

  private final Map<String, List<ToolSpec>> tools = new ConcurrentHashMap<>();

  /** Each lent tool's answer, by {@code <airlock>/<tool>}. */
  private final Map<String, Function<Map<String, Object>, String>> answers =
      new ConcurrentHashMap<>();

  private final AtomicInteger reads = new AtomicInteger();
  private final List<ListRequest> lists = new CopyOnWriteArrayList<>();
  private final List<Call> calls = new CopyOnWriteArrayList<>();
  private volatile Runnable onAsk = () -> {};

  /** borrowed.json from now on: these lendings, in this order. */
  public FakeLenders lending(Borrowed.Entry... lendings) {
    borrowed = new Borrowed(List.of(lendings));
    return this;
  }

  /**
   * A tool the airlock's list holds, with its description and input schema, and the text its call
   * answers; an answer that throws {@link ToolCallFailedException} is the call's failure.
   */
  public FakeLenders tool(
      String airlock,
      String tool,
      String inputSchema,
      Function<Map<String, Object>, String> answer) {
    tools
        .computeIfAbsent(airlock, key -> new CopyOnWriteArrayList<>())
        .add(new ToolSpec(tool, tool + " as " + airlock + " lends it", inputSchema));
    answers.put(airlock + "/" + tool, answer);
    return this;
  }

  /** What the airlock's list comes to from now on, whatever tools it was given. */
  public FakeLenders listing(String airlock, Lenders.Listing listing) {
    listings.put(airlock, listing);
    return this;
  }

  /**
   * Runs on the exchange's own thread at the start of every list and call, where the real client
   * reads the person's token and the current span.
   */
  public FakeLenders onAsk(Runnable hook) {
    onAsk = hook;
    return this;
  }

  /** How many times borrowed.json was read. */
  public int reads() {
    return reads.get();
  }

  public List<ListRequest> lists() {
    return lists;
  }

  public List<Call> calls() {
    return calls;
  }

  @Override
  public Borrowed borrowed() {
    reads.incrementAndGet();
    return borrowed;
  }

  @Override
  public Map<String, Lenders.Listing> list(
      List<Borrowed.Entry> lendings, String borrowingVersion, Duration budget) {
    onAsk.run();
    lists.add(new ListRequest(List.copyOf(lendings), borrowingVersion, budget));
    Map<String, Lenders.Listing> listed = new LinkedHashMap<>();
    for (Borrowed.Entry lending : lendings) {
      listed.put(
          lending.airlock(),
          listings.getOrDefault(
              lending.airlock(),
              new Lenders.Listing.Listed(tools.getOrDefault(lending.airlock(), List.of()))));
    }
    return listed;
  }

  /** A tool the test gave no answer is one the entry no longer lends, as its -32602 says. */
  @Override
  public String call(
      Borrowed.Entry lending,
      String tool,
      Map<String, Object> arguments,
      String borrowingVersion,
      Duration timeout) {
    onAsk.run();
    calls.add(new Call(lending.airlock(), tool, arguments, borrowingVersion, timeout));
    Function<Map<String, Object>, String> answer = answers.get(lending.airlock() + "/" + tool);
    if (answer == null) {
      throw ToolCallFailedException.borrowed(
          ToolCallFailedException.NO_LONGER_LENT, ToolCallFailedException.NOT_LENT);
    }
    return answer.apply(arguments);
  }

  /**
   * A lending as the controller writes it, of an airlock or a connector: its url the address of its
   * fields, its secret the base64url of {@code borrowing conformance secret <number>}, which says
   * it is none.
   */
  private static Borrowed.Entry entry(
      String space,
      String airlock,
      String version,
      String kind,
      String number,
      List<String> tools) {
    String secret =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                ("borrowing conformance secret " + number).getBytes(StandardCharsets.UTF_8));
    return new Borrowed.Entry(
        space, airlock, version, kind, Borrowed.address(space, airlock, version), secret, tools);
  }
}
