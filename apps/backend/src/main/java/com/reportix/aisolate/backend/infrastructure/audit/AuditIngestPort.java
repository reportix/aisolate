package com.reportix.aisolate.backend.infrastructure.audit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.apache.catalina.connector.Connector;
import org.apache.tomcat.util.threads.VirtualThreadExecutor;
import org.springframework.boot.thread.Threading;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The ingest port: a connector of its own, which the NetworkPolicies let the airlock and tool
 * server pods reach and nothing else. It answers {@code POST /v1/audit/events}, {@code POST
 * /v1/audit/keys}, {@code POST /v1/conversations/open}, {@code POST /v1/conversations/exchanges},
 * {@code GET /v1/code/...}, and a person's history: {@code GET} and {@code DELETE} of {@code
 * /v1/conversations/{space}/{airlock}} and of {@code /v1/conversations/{space}/{airlock}/{id}}. It
 * answers nothing more, and the API port never answers those: a pod that holds a person's token
 * gains no API through it. The API's JWT check is not in their way; each checks the airlock's token
 * itself. The open and the history alone take a person's token, to know whose conversations they
 * answer: each checks that token against the users' identity provider, never the operators'.
 */
@Configuration
public class AuditIngestPort {

  public static final String PATH = "/v1/audit/events";

  /** A person's audit key, for the pod that seals their lines. */
  public static final String KEYS_PATH = "/v1/audit/keys";

  /** An airlock's code, {@code <space>/<airlock>/<digest>} below it. */
  public static final String CODE_PATH = "/v1/code";

  /** POST …/open, POST …/exchanges and a person's history, here alone. */
  public static final String CONVERSATIONS_PATH = "/v1/conversations";

  /** A pod's two calls for a person's conversation. */
  private static final Set<String> CONVERSATION_CALLS =
      Set.of(CONVERSATIONS_PATH + "/open", CONVERSATIONS_PATH + "/exchanges");

  /**
   * A person's history, a GET or a DELETE: {@code <space>/<airlock>}, or {@code
   * <space>/<airlock>/<id>}. Two segments at least, so the API's {@code /v1/conversations} and the
   * open's path asked otherwise stay outside it.
   */
  private static final Pattern HISTORY =
      Pattern.compile(Pattern.quote(CONVERSATIONS_PATH) + "/[^/]+/[^/]+(/[^/]+)?");

  /**
   * Spring Boot gives the API's connector, and it alone, virtual threads: with {@code
   * spring.threads.virtual.enabled} it sets a {@link VirtualThreadExecutor} on that connector's
   * protocol handler. This one is given the same, or it would run on Tomcat's 200 platform threads,
   * and opens waiting on the users' identity provider could take every one of them from the audit
   * endpoints, which a pod needs to admit an asker at all.
   */
  @Bean
  Connector auditIngestConnector(AuditProperties properties, Environment environment) {
    Connector connector = new Connector();
    connector.setPort(properties.ingestPort());
    if (Threading.VIRTUAL.isActive(environment)) {
      connector.getProtocolHandler().setExecutor(new VirtualThreadExecutor("tomcat-ingest-"));
    }
    return connector;
  }

  @Bean
  WebServerFactoryCustomizer<TomcatServletWebServerFactory> auditIngestConnectorOnTomcat(
      Connector auditIngestConnector) {
    return factory -> factory.addAdditionalConnectors(auditIngestConnector);
  }

  /** Before Spring Security: a request in the wrong place is 404 before any token is read. */
  @Bean
  FilterRegistrationBean<OncePerRequestFilter> auditIngestOnItsPortOnly(
      Connector auditIngestConnector) {
    FilterRegistrationBean<OncePerRequestFilter> registration =
        new FilterRegistrationBean<>(
            new OncePerRequestFilter() {
              @Override
              protected void doFilterInternal(
                  HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                  throws ServletException, IOException {
                boolean onIngestPort =
                    request.getLocalPort() == auditIngestConnector.getLocalPort();
                // The path as the container decoded it, which is what the handlers' mapping
                // matches: judged by the raw URI, /v1/audit/%65vents would pass on the API port
                // and reach the ingest.
                String path =
                    request.getServletPath() + Objects.toString(request.getPathInfo(), "");
                String method = request.getMethod();
                boolean ingest =
                    ("POST".equals(method)
                            && (PATH.equals(path)
                                || KEYS_PATH.equals(path)
                                || CONVERSATION_CALLS.contains(path)))
                        || ("GET".equals(method) && path.startsWith(CODE_PATH + "/"))
                        || (("GET".equals(method) || "DELETE".equals(method))
                            && HISTORY.matcher(path).matches());
                if (onIngestPort != ingest) {
                  response.setStatus(HttpServletResponse.SC_NOT_FOUND);
                  response.setContentType("application/problem+json");
                  response.getWriter().write("{\"status\":404,\"title\":\"Not Found\"}");
                  return;
                }
                chain.doFilter(request, response);
              }
            });
    registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
    return registration;
  }

  @Bean
  @Order(Ordered.HIGHEST_PRECEDENCE)
  SecurityFilterChain auditIngestSecurity(HttpSecurity http, Connector auditIngestConnector)
      throws Exception {
    return http.securityMatcher(
            request -> request.getLocalPort() == auditIngestConnector.getLocalPort())
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .csrf(csrf -> csrf.disable())
        .authorizeHttpRequests(auth -> auth.anyRequest().permitAll())
        .build();
  }
}
