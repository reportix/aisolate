package com.reportix.aisolate.airlock.support;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.airlock.domain.chat.ToolEvidence;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stands in for the pod's MCP server: declared tools plus canned evidence per tool call.
 * Thread-safe: the saturation tests drive two exchanges through one instance at the same time.
 */
public final class FakeToolClient implements McpToolClient {

  /** One tools/call as the tool server would see it: the arguments and the {@code _meta} pins. */
  public record Call(String tool, Map<String, Object> args, String airlock, String revision) {}

  /**
   * One call relayed from the door or the lending entry, as the tool server would see it: the
   * arguments, the pin, the borrower's mark and the security context the call was made in, whose
   * token the real client sends as the bearer.
   *
   * @param borrower the borrowing airlock a lent call's mark names; null for a call from the door
   */
  public record Relay(
      String tool,
      Map<String, Object> args,
      String airlock,
      String version,
      String revision,
      Authentication caller,
      String borrower) {}

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** The fingerprint of the restrictions every result of {@link #evidence} says it applied. */
  public static final String OBLIGATIONS_HASH =
      "732253eaaa19f7abaacbb6dded8cfd9ac7f515f04c99acf74e31948672302ee5";

  private final List<ToolSpec> tools = new CopyOnWriteArrayList<>();
  private final Map<String, Function<Map<String, Object>, String>> handlers =
      new ConcurrentHashMap<>();
  private final List<Call> calls = new CopyOnWriteArrayList<>();
  private final List<Relay> relays = new CopyOnWriteArrayList<>();
  private final AtomicInteger listings = new AtomicInteger();
  private volatile boolean unreachable;

  /**
   * What the calling thread's security context held at each call, null when nothing: exactly what
   * the real MCP client reads there. Recorded, never checked here, so unit tests without a security
   * context are unaffected.
   */
  private final List<Authentication> callerAuthentications = new CopyOnWriteArrayList<>();

  public FakeToolClient tool(String name, Function<Map<String, Object>, String> handler) {
    return tool(name, "{\"type\":\"object\",\"properties\":{}}", handler);
  }

  public FakeToolClient tool(
      String name, String inputSchema, Function<Map<String, Object>, String> handler) {
    tools.add(new ToolSpec(name, name + " description", inputSchema));
    handlers.put(name, handler);
    return this;
  }

  /** Every {@code tools/list} fails the way the real client reports a server it cannot reach. */
  public FakeToolClient unreachable() {
    unreachable = true;
    return this;
  }

  public List<Call> calls() {
    return calls;
  }

  public List<Authentication> callerAuthentications() {
    return callerAuthentications;
  }

  public List<Relay> relays() {
    return relays;
  }

  /** How many times the MCP server was asked for its tools. */
  public int listings() {
    return listings.get();
  }

  @Override
  public List<ToolSpec> listTools(AirlockDefinition airlock) {
    listings.incrementAndGet();
    callerAuthentications.add(SecurityContextHolder.getContext().getAuthentication());
    if (unreachable) {
      throw new ToolCallFailedException("the tool server could not be reached");
    }
    return List.copyOf(tools);
  }

  @Override
  public String callTool(String name, Map<String, Object> arguments, AirlockDefinition airlock) {
    callerAuthentications.add(SecurityContextHolder.getContext().getAuthentication());
    calls.add(new Call(name, arguments, airlock.id(), airlock.revision()));
    Function<Map<String, Object>, String> handler = handlers.get(name);
    if (handler == null) {
      throw new ToolCallFailedException("unknown tool " + name);
    }
    return handler.apply(arguments);
  }

  /**
   * The handler's evidence as a result; a {@link ToolCallFailedException} it throws is the tool
   * server's error result, returned as the real client returns it. Anything else it throws escapes,
   * as a transport failure or a broken client would.
   */
  @Override
  public Relayed relay(String name, Map<String, Object> arguments, AirlockDefinition airlock) {
    return relayed(name, arguments, airlock, null);
  }

  /** As {@link #relay}, the borrower's mark recorded with the call. */
  @Override
  public Relayed relayLent(
      String name, Map<String, Object> arguments, AirlockDefinition airlock, String borrower) {
    return relayed(name, arguments, airlock, borrower);
  }

  private Relayed relayed(
      String name, Map<String, Object> arguments, AirlockDefinition airlock, String borrower) {
    Authentication caller = SecurityContextHolder.getContext().getAuthentication();
    callerAuthentications.add(caller);
    relays.add(
        new Relay(
            name,
            arguments,
            airlock.id(),
            airlock.version(),
            airlock.revision(),
            caller,
            borrower));
    Function<Map<String, Object>, String> handler = handlers.get(name);
    if (handler == null) {
      return new Relayed("Unknown tool: " + name, true, ToolCallFailedException.FAILED, null);
    }
    try {
      return new Relayed(handler.apply(arguments), false, null, null);
    } catch (ToolCallFailedException errorResult) {
      return new Relayed(
          errorResult.getMessage(), true, errorResult.getError(), errorResult.getDataSource());
    }
  }

  /** Evidence JSON as a tool server produces it. */
  public static String evidence(int rowCount, String... rules) {
    Map<String, Object> row = new LinkedHashMap<>();
    row.put("full_name", "Eric Lindholm");
    row.put("gross_salary", 78000);
    return JSON.writeValueAsString(
        new ToolEvidence(
            "hr.compensation",
            rowCount,
            List.of("full_name", "gross_salary"),
            rowCount == 0 ? List.of() : List.of(row),
            "1",
            List.of(rules),
            "abc123def456",
            "acme_hr",
            new ToolEvidence.Labels(
                null,
                "full_name",
                null,
                Map.of("gross_salary", "EUR"),
                Map.of(),
                Map.of(),
                List.of(),
                null,
                List.of(),
                List.of()),
            OBLIGATIONS_HASH));
  }
}
