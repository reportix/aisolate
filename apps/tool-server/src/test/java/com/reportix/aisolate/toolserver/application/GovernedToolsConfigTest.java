package com.reportix.aisolate.toolserver.application;

import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.reportix.aisolate.sdk.Result;
import com.reportix.aisolate.sdk.Tool;
import com.reportix.aisolate.toolserver.domain.GovernedQueryService;
import com.reportix.aisolate.toolserver.domain.PluginCatalog;
import com.reportix.aisolate.toolserver.domain.PolicySource;
import io.modelcontextprotocol.common.McpTransportContext;
import io.modelcontextprotocol.server.McpStatelessServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.spec.McpSchema;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/**
 * The server's own reading of the door's mark: from the {@code _meta} of a call as the SDK hands it
 * to the tool's handler, to the query it runs. The conformance runner judges the mark with {@link
 * GovernedToolsConfig#readDoor} and passes the outcome on, so it never sees what the handler itself
 * reads.
 */
class GovernedToolsConfigTest {

  private final GovernedQueryService governedQuery = mock(GovernedQueryService.class);
  private final PluginCatalog catalog = mock(PluginCatalog.class);
  private final PolicySource policies = mock(PolicySource.class);

  @AfterEach
  void forgetTheToken() {
    SecurityContextHolder.clearContext();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("marks")
  void givenACallWhoseMetaHoldsAMark_whenItsToolIsCalled_thenTheQueryIsMarkedForTrueAlone(
      Object mark, boolean marked) {
    // Arrange: one published tool; a call with the version's pin and the mark as a caller could
    // set it
    when(catalog.listPublishedTools(any()))
        .thenReturn(
            List.of(
                new Tool(
                    "read_records",
                    "Reads the records the caller may see",
                    Map.of("type", "object"),
                    (query, arguments) -> null)));
    when(governedQuery.call(any(), any(), any(), any(), anyBoolean(), any(), any()))
        .thenReturn(Result.empty("hr.compensation", "0123456789ab"));
    SyncToolSpecification tool =
        new GovernedToolsConfig(governedQuery, catalog, policies).toolSpecifications().getFirst();
    Map<String, Object> meta = new HashMap<>();
    meta.put("airlock", "hr-assistant");
    meta.put("version", "v1");
    meta.put("revision", "0123456789ab");
    meta.put("door", mark);
    SecurityContextHolder.getContext()
        .setAuthentication(
            new JwtAuthenticationToken(
                Jwt.withTokenValue("a-token")
                    .header("alg", "RS256")
                    .claim("sub", "u-1")
                    .claim("azp", "agents")
                    .build()));

    // Act
    tool.callHandler()
        .apply(
            McpTransportContext.EMPTY,
            new McpSchema.CallToolRequest("read_records", Map.of(), meta));

    // Assert: the pin as sent, and the mark only for the JSON value true
    verify(governedQuery)
        .call(
            any(),
            eq("hr-assistant"),
            eq("v1"),
            eq("0123456789ab"),
            eq(marked),
            eq("read_records"),
            eq(Map.of()));
  }

  static Stream<Arguments> marks() {
    return Stream.of(
        arguments(named("true marks it", true), true),
        arguments(named("the string \"true\" does not", "true"), false),
        arguments(named("the number 1 does not", 1), false),
        arguments(named("false does not", false), false));
  }
}
