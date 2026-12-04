package com.reportix.aisolate.airlock.infrastructure.door;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.domain.chat.McpToolClient;
import com.reportix.aisolate.airlock.domain.chat.ToolCallFailedException;
import com.reportix.aisolate.airlock.domain.door.DoorCaller;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.json.McpJsonMapper;
import io.modelcontextprotocol.json.jackson3.JacksonMcpJsonMapper;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.McpStatelessSyncServer;
import io.modelcontextprotocol.spec.McpSchema;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * The MCP server behind each version's door: the SDK's stateless server of the handshake era, one
 * per version this pod serves (one per pod in a cluster), built at the version's first admitted
 * request. It runs its handlers on the request's thread ({@code immediateExecution}), where the
 * person's token and the request's observation are, and leaves the arguments to the MCP server,
 * which words its own refusals ({@code validateToolInputs} off).
 */
@Configuration
@Slf4j
public class DoorConfig {

  /**
   * The SDK's JSON for the door: decimals read as {@code BigDecimal}, so a call's arguments reach
   * its handler as the values sent.
   */
  static final McpJsonMapper JSON =
      new JacksonMcpJsonMapper(
          JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build());

  /** What a listed tool answers until the door relays calls. */
  static final BiFunction<McpTransportContext, McpSchema.CallToolRequest, McpSchema.CallToolResult>
      NOT_RELAYED =
          (context, request) ->
              McpSchema.CallToolResult.builder()
                  .isError(true)
                  .addTextContent("not relayed yet")
                  .build();

  @Bean
  Doors doors(McpToolClient toolServer) {
    return new Doors(toolServer);
  }

  /** The door of every version this pod serves, each made at its first admitted request. */
  public static final class Doors {

    private final McpToolClient toolServer;
    private final Map<String, Door> byVersion = new ConcurrentHashMap<>();

    Doors(McpToolClient toolServer) {
      this.toolServer = toolServer;
    }

    /** The version's door; building one does no I/O. */
    public Door of(AirlockDefinition airlock) {
      return byVersion.computeIfAbsent(
          airlock.spaceId() + "/" + airlock.id() + "/" + airlock.version(),
          key -> new Door(airlock, toolServer));
    }
  }

  /** One version's door: its MCP server, the transport the server answers through, its tools. */
  public static final class Door {

    private final AirlockDefinition airlock;
    private final McpToolClient toolServer;
    private final DoorTransport transport = new DoorTransport();
    private final McpStatelessSyncServer server;
    private volatile boolean toolsAdded;

    Door(AirlockDefinition airlock, McpToolClient toolServer) {
      this.airlock = airlock;
      this.toolServer = toolServer;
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
     * the server does not list is left out and logged. Asked at every admitted request until a
     * listing succeeds, so a server that was down at the first is listed at the next.
     *
     * @throws ToolCallFailedException the MCP server could not be reached or rejected the listing:
     *     no tool is added, and the next request tries again
     */
    public void addTools() {
      if (toolsAdded) {
        return;
      }
      synchronized (this) {
        if (toolsAdded) {
          return;
        }
        // On the request's thread: the listing goes as the admitted person
        Map<String, McpToolClient.ToolSpec> listed =
            toolServer.listTools(airlock).stream()
                .collect(
                    Collectors.toMap(
                        McpToolClient.ToolSpec::name, Function.identity(), (first, next) -> first));
        for (String name : airlock.tools()) {
          McpToolClient.ToolSpec spec = listed.get(name);
          if (spec == null) {
            log.warn(
                "{}: its MCP server does not list tool {}, so its door leaves it out", key(), name);
            continue;
          }
          try {
            server.addTool(specificationOf(spec));
          } catch (RuntimeException refused) {
            // The SDK refuses a schema it cannot read; the rest of the version's tools stay
            log.warn(
                "{}: tool {} is left out of its door: {}",
                key(),
                name,
                refused.getClass().getSimpleName());
          }
        }
        toolsAdded = true;
      }
    }

    /**
     * The server's answer to one request, as the JSON the door writes. The caller travels in the
     * transport context under {@link DoorCaller#KEY}.
     *
     * @param body the request as sent, already read by the door as one request
     */
    public String answer(DoorCaller caller, String body) {
      try {
        McpSchema.JSONRPCRequest request = JSON.readValue(body, McpSchema.JSONRPCRequest.class);
        McpSchema.JSONRPCResponse response = transport.request(contextOf(caller), request);
        return JSON.writeValueAsString(response);
      } catch (IOException unreadable) {
        // DoorRequest.parse refused every body the SDK's request cannot hold (not one request, an
        // id that is no string, int or long); one that still fails here is a bug: a 500
        throw new UncheckedIOException(unreadable);
      }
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

    private static SyncToolSpecification specificationOf(McpToolClient.ToolSpec spec) {
      McpSchema.Tool tool =
          McpSchema.Tool.builder(spec.name(), JSON, spec.inputSchema())
              .description(spec.description())
              .build();
      return new SyncToolSpecification(tool, NOT_RELAYED);
    }

    private String key() {
      return airlock.spaceId() + "/" + airlock.id() + "/" + airlock.version();
    }
  }
}
