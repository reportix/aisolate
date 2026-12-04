package com.reportix.aisolate.airlock.infrastructure.door;

import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerHandler;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStatelessServerTransport;
import io.modelcontextprotocol.spec.ProtocolVersions;
import java.util.List;
import reactor.core.publisher.Mono;

/**
 * The SDK's stateless server behind the door, with no transport of its own: the door's controller
 * reads, checks and admits each request, then hands it to the handler the server set here, on the
 * request's thread. Spring Security's 401, the problem documents and the door's own JSON-RPC errors
 * stay the pod's; the SDK writes the handshake, the list and a call's result.
 */
public final class DoorTransport implements McpStatelessServerTransport {

  /**
   * The handshake era's versions, the latest last: the server answers a client's version when it is
   * one of these, the latest otherwise. The 2026-07-28 era is not spoken here.
   */
  public static final List<String> PROTOCOL_VERSIONS =
      List.of(
          ProtocolVersions.MCP_2024_11_05,
          ProtocolVersions.MCP_2025_03_26,
          ProtocolVersions.MCP_2025_06_18,
          ProtocolVersions.MCP_2025_11_25);

  private volatile McpStatelessServerHandler handler;

  @Override
  public void setMcpHandler(McpStatelessServerHandler handler) {
    this.handler = handler;
  }

  /** Nothing to close: the pod's web server holds the connections. */
  @Override
  public Mono<Void> closeGracefully() {
    return Mono.empty();
  }

  @Override
  public List<String> protocolVersions() {
    return PROTOCOL_VERSIONS;
  }

  /**
   * The server's answer to one request, on this thread: the server runs its handlers immediately,
   * so a tool's handler sees the request's security context and observation.
   */
  McpSchema.JSONRPCResponse request(McpTransportContext context, McpSchema.JSONRPCRequest request) {
    return handler
        .handleRequest(context, request)
        .contextWrite(reactor -> reactor.put(McpTransportContext.KEY, context))
        .block();
  }

  /** A notification the door passes on; nothing answers it. */
  void notification(McpTransportContext context, McpSchema.JSONRPCNotification notification) {
    handler
        .handleNotification(context, notification)
        .contextWrite(reactor -> reactor.put(McpTransportContext.KEY, context))
        .block();
  }
}
