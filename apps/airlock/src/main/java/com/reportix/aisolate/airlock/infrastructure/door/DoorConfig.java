package com.reportix.aisolate.airlock.infrastructure.door;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.airlock.domain.door.DoorCaller;
import com.reportix.aisolate.airlock.domain.door.DoorCalls;
import com.reportix.aisolate.airlock.domain.door.DoorLimit;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
import com.reportix.aisolate.airlock.infrastructure.config.AirlockProperties;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.InstantSource;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.io.JsonStringEncoder;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The MCP server behind each version's door: the SDK's stateless server of the handshake era, one
 * per version this pod serves (one per pod in a cluster), built at the version's first admitted
 * request. The lending entry has a server of the same kind for each request, holding the tools lent
 * to the borrowing airlock alone. It runs its handlers on the request's thread ({@code
 * immediateExecution}), where the person's token and the request's observation are, and leaves the
 * arguments to the MCP server, which words its own refusals ({@code validateToolInputs} off).
 */
@Configuration
@Slf4j
public class DoorConfig {

  /**
   * The SDK's JSON for the door: decimals read as {@code BigDecimal}, so a tool's input schema is
   * listed with the numbers its MCP server wrote. A call's arguments never pass through it: the
   * handler relays the door's own reading of them.
   */
  static final McpJsonMapper JSON =
      new JacksonMcpJsonMapper(
          JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build());

  @Bean
  Doors doors(McpToolClient toolServer, DoorCalls calls) {
    return new Doors(toolServer, calls);
  }

  /**
   * The install's figure and how many pods of the version share it, as the controller renders them;
   * the JVM's monotonic clock, which a test's replaces.
   */
  @Bean
  DoorLimit doorLimit(AirlockProperties properties, ObjectProvider<InstantSource> clock) {
    return new DoorLimit(
        properties.tools().callsPerMinute(),
        properties.tools().pods(),
        clock.getIfUnique(DoorLimit::monotonic));
  }

  /** The door of every version this pod serves, each made at its first admitted request. */
  public static final class Doors {

    private final McpToolClient toolServer;
    private final DoorCalls calls;
    private final Map<String, Door> byVersion = new ConcurrentHashMap<>();

    /**
     * The lent tools whose leaving out the entry's doors have logged, by version and tool: a door
     * there is made per request, so without it each request would log again what one line says.
     */
    private final Set<String> leftOutAtTheEntry = ConcurrentHashMap.newKeySet();

    Doors(McpToolClient toolServer, DoorCalls calls) {
      this.toolServer = toolServer;
      this.calls = calls;
    }

    /** The version's door; building one does no I/O. */
    public Door of(AirlockDefinition airlock) {
      return byVersion.computeIfAbsent(
          airlock.spaceId() + "/" + airlock.id() + "/" + airlock.version(),
          key -> new Door(airlock, toolServer, calls));
    }

    /**
     * A door for one request at the lending entry: its tools those of {@code lent} that the version
     * lists, in the lending's order, and never kept, so the next request sees the lending as
     * lent.json has it then, and a server that holds the lent tools alone can neither list nor call
     * another. Building one does no I/O.
     *
     * @param lent the tools the lending lends to the borrowing airlock; none for a person the
     *     lending airlock does not admit, whose door lists nothing
     */
    public Door lent(AirlockDefinition airlock, List<String> lent) {
      return new Door(
          airlock,
          lent.stream().filter(airlock.tools()::contains).distinct().toList(),
          toolServer,
          calls,
          leftOutAtTheEntry);
    }
  }

  /** One version's door: its MCP server, the transport the server answers through, its tools. */
  public static final class Door {

    private final AirlockDefinition airlock;

    /** The tools it may add: the version's, or at the lending entry those lent of them. */
    private final List<String> tools;

    private final McpToolClient toolServer;
    private final DoorCalls calls;

    /**
     * The tools whose leaving out has been logged, by version and tool: the door's own, which adds
     * its tools once, or the pod's for the entry's doors, so each is logged once per pod.
     */
    private final Set<String> leftOut;

    private final DoorTransport transport = new DoorTransport();
    private final McpStatelessSyncServer server;
    private volatile boolean toolsAdded;

    /** The tools added to the server, set once with {@link #toolsAdded}. */
    private volatile Set<String> served = Set.of();

    Door(AirlockDefinition airlock, McpToolClient toolServer, DoorCalls calls) {
      this(airlock, airlock.tools(), toolServer, calls, ConcurrentHashMap.newKeySet());
    }

    private Door(
        AirlockDefinition airlock,
        List<String> tools,
        McpToolClient toolServer,
        DoorCalls calls,
        Set<String> leftOut) {
      this.airlock = airlock;
      this.tools = tools;
      this.toolServer = toolServer;
      this.calls = calls;
      this.leftOut = leftOut;
      this.server =
          McpServer.sync(transport)
              .serverInfo(airlock.spaceId() + "/" + airlock.id(), airlock.version())
              .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
              .immediateExecution(true)
              .validateToolInputs(false)
              .jsonMapper(JSON)
              .build();
    }

    /**
     * Adds the version's tools to its server once: those its MCP server lists, in the version's
     * order, each with the name, description and input schema the server gives it. A version's tool
     * the server does not list is left out and logged, and so is one whose name is outside MCP's
     * grammar, which no call could name. Asked at every admitted request until a listing succeeds,
     * so a server that was down at the first is listed at the next. A door with no tool to add asks
     * the MCP server nothing.
     *
     * @return null once the tools are added; else the pod's fixed sentence of why the MCP server
     *     could not list them, no tool added and the next request trying again: rejected when the
     *     MCP client says so, unreachable for any other failure, as the Python door says it. The
     *     failure is logged by its type alone: the client's failures quote the request
     */
    public String addTools() {
      if (toolsAdded) {
        return null;
      }
      synchronized (this) {
        if (toolsAdded) {
          return null;
        }
        if (tools.isEmpty()) {
          // A person the lending does not admit gets such a door: they cost the server nothing
          toolsAdded = true;
          return null;
        }
        Map<String, McpToolClient.ToolSpec> listed;
        try {
          // On the request's thread: the listing goes as the admitted person
          listed =
              toolServer.listTools(airlock).stream()
                  .collect(
                      Collectors.toMap(
                          McpToolClient.ToolSpec::name,
                          Function.identity(),
                          (first, next) -> first));
        } catch (RuntimeException unlisted) {
          log.warn(
              "the door of {} could not list its tools: {}",
              key(),
              unlisted.getClass().getSimpleName());
          // The client's own sentence, one of two; anything else it could carry is not passed on
          return unlisted instanceof ToolCallFailedException failed
                  && ToolCallFailedException.SERVER_REJECTED.equals(failed.getMessage())
              ? ToolCallFailedException.SERVER_REJECTED
              : ToolCallFailedException.SERVER_UNREACHABLE;
        }
        Set<String> added = new LinkedHashSet<>();
        for (String name : tools) {
          McpToolClient.ToolSpec spec = listed.get(name);
          if (!DoorRequest.isToolName(name)) {
            // A call naming it is refused as no request: the door never lists what it would refuse.
            // Escaped as a JSON string: a newline in it would start a line of its own on stdout
            if (firstLeftOut(name)) {
              log.warn(
                  "{}: tool \"{}\" is no MCP tool name, so its door leaves it out",
                  key(),
                  new String(JsonStringEncoder.getInstance().quoteAsCharArray(name)));
            }
            continue;
          }
          if (spec == null) {
            if (firstLeftOut(name)) {
              log.warn(
                  "{}: its MCP server does not list tool {}, so its door leaves it out",
                  key(),
                  name);
            }
            continue;
          }
          try {
            server.addTool(specificationOf(spec));
            added.add(name);
          } catch (RuntimeException refused) {
            // The SDK refuses a schema it cannot read; the rest of the version's tools stay
            if (firstLeftOut(name)) {
              log.warn(
                  "{}: tool {} is left out of its door: {}",
                  key(),
                  name,
                  refused.getClass().getSimpleName());
            }
          }
        }
        served = Set.copyOf(added);
        toolsAdded = true;
        return null;
      }
    }

    /**
     * Whether the door serves this tool: one its version lists and its MCP server listed. Any other
     * is unknown here, whether the version lists it or not, as the SDK would otherwise answer it in
     * words of its own.
     */
    public boolean serves(String tool) {
      return served.contains(tool);
    }

    /**
     * The server's answer to one request, as the JSON the door writes. The caller travels in the
     * transport context under {@link DoorCaller#KEY}.
     *
     * @param request the request as the door read it: the SDK is handed {@link #wire} of it, never
     *     the body, as the Python door's {@code _wire}
     */
    public String answer(DoorCaller caller, DoorRequest request) {
      return written(transport.request(contextOf(caller), wire(request)));
    }

    /**
     * The JSON-RPC answer of a call the lending entry answers itself, as {@link #answer} gives the
     * server's: the request's id and the result, written by the SDK's mapper, so a borrower reads
     * it as any other call's.
     */
    public static String answered(DoorRequest request, McpSchema.CallToolResult result) {
      return written(
          new McpSchema.JSONRPCResponse(McpSchema.JSONRPC_VERSION, request.id(), result, null));
    }

    private static String written(McpSchema.JSONRPCResponse response) {
      try {
        return JSON.writeValueAsString(response);
      } catch (IOException unwritable) {
        // The SDK's own result, of the door's own types: a bug, which the door answers 500
        throw new UncheckedIOException(unwritable);
      }
    }

    /**
     * The request as the SDK reads it, built from the door's reading alone: an {@code initialize}
     * offers its version and nothing else (an empty one, which the SDK answers with the latest,
     * when it offers none as text); a call names its tool alone, its handler relaying the arguments
     * the door read ({@link DoorCaller#arguments}); a list carries nothing. So a field the door
     * never checks, a call's own {@code _meta} of any type or an {@code initialize}'s capabilities,
     * is never read by the SDK, whose conversion of it could fail with the caller's text in its
     * message.
     */
    static McpSchema.JSONRPCRequest wire(DoorRequest request) {
      Object params =
          switch (request.method()) {
            case DoorRequest.INITIALIZE ->
                Map.of(
                    "protocolVersion",
                    request.protocolVersion() == null ? "" : request.protocolVersion(),
                    "capabilities",
                    Map.of(),
                    "clientInfo",
                    Map.of("name", "", "version", ""));
            case DoorRequest.TOOLS_CALL -> Map.of("name", request.tool());
            default -> null;
          };
      return new McpSchema.JSONRPCRequest(
          McpSchema.JSONRPC_VERSION, request.method(), request.id(), params);
    }

    /** A notification the server takes: nothing answers it. */
    public void notification(DoorCaller caller, String method) {
      transport.notification(
          contextOf(caller),
          new McpSchema.JSONRPCNotification(McpSchema.JSONRPC_VERSION, method, null));
    }

    private static McpTransportContext contextOf(DoorCaller caller) {
      return McpTransportContext.create(Map.of(DoorCaller.KEY, caller));
    }

    /**
     * The tool as its server lists it, its calls relayed by {@link DoorCalls}, which never throws:
     * the SDK would answer an exception with its message.
     */
    private SyncToolSpecification specificationOf(McpToolClient.ToolSpec spec) {
      McpSchema.Tool tool =
          McpSchema.Tool.builder(spec.name(), JSON, spec.inputSchema())
              .description(spec.description())
              .build();
      return new SyncToolSpecification(
          tool,
          (context, request) -> {
            DoorCaller caller = (DoorCaller) context.get(DoorCaller.KEY);
            return calls.call(caller, request.name(), caller.arguments());
          });
    }

    private String key() {
      return airlock.spaceId() + "/" + airlock.id() + "/" + airlock.version();
    }

    /** Whether this is the first time the tool is left out of this version's door. */
    private boolean firstLeftOut(String name) {
      return leftOut.add(key() + "/" + name);
    }
  }
}
