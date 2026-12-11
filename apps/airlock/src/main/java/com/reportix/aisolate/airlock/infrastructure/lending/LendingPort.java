package com.reportix.aisolate.airlock.infrastructure.lending;

import com.reportix.aisolate.airlock.domain.airlock.AirlockAdmissionService;
import com.reportix.aisolate.airlock.infrastructure.config.AirlockProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.function.Supplier;
import org.apache.catalina.connector.Connector;
import org.apache.tomcat.util.threads.VirtualThreadExecutor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.thread.Threading;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.util.function.SingletonSupplier;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The lending port: a connector of its own, on which a borrowing airlock's pod asks for the tools
 * this version lends it, at {@link LendingGate#PATH} with a lending's secret. Everything else on
 * that port is the 404 of {@link LendingGate#notFound}, and so is the lending path on every other
 * port: a lending's secret opens nothing on the port the Ingress reaches. So is what the connector
 * refuses itself on that port, by its error page, and so is every request to a pod that lends from
 * no version ({@link AirlockAdmissionService#lender}): it serves none, several or a gateway. A chat
 * version lends its MCP server's tools there, a connector its tool server's. All of it exists when
 * the controller names a lending directory, which it does for every chat version and every
 * connector and for no gateway; without one the pod opens no such port.
 */
@Configuration
@Conditional(LendingPort.DirectorySet.class)
public class LendingPort {

  /**
   * After {@code OwnTraceFilter} and the server's observation, which run first, and before Spring
   * Security: a request that is not a lending's is 404 before any token is read.
   */
  static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

  /**
   * Spring Boot gives the pod's own connector, and it alone, virtual threads: this one is given the
   * same, or it would run on Tomcat's 200 platform threads.
   */
  @Bean
  Connector lendingConnector(AirlockProperties properties, Environment environment) {
    Connector connector = new Connector();
    connector.setPort(properties.lending().port());
    if (Threading.VIRTUAL.isActive(environment)) {
      connector.getProtocolHandler().setExecutor(new VirtualThreadExecutor("tomcat-lending-"));
    }
    return connector;
  }

  @Bean
  WebServerFactoryCustomizer<TomcatServletWebServerFactory> lendingConnectorOnTomcat(
      Connector lendingConnector) {
    return factory -> factory.addAdditionalConnectors(lendingConnector);
  }

  @Bean
  LendingGate lendingGate(AirlockProperties properties, Connector lendingConnector) {
    return new LendingGate(properties.lending().dir(), lendingConnector::getLocalPort);
  }

  /**
   * The pod's admission is looked up at the first request, not when the filter is made: the filter
   * needs nothing else to start, and without it a request on the lending port is the 404.
   */
  @Bean
  FilterRegistrationBean<OncePerRequestFilter> lendingOnItsPortOnly(
      LendingGate lendingGate, ObjectProvider<AirlockAdmissionService> admission) {
    Supplier<AirlockAdmissionService> admissions = SingletonSupplier.of(admission::getIfAvailable);
    FilterRegistrationBean<OncePerRequestFilter> registration =
        new FilterRegistrationBean<>(
            new OncePerRequestFilter() {
              /**
               * What the connector refuses itself, before any filter runs (a TRACE, a path under
               * WEB-INF or META-INF), it sends to the error page, where Spring Security would
               * answer its 401 and its challenge: that dispatch is judged too, by the request as it
               * arrived.
               */
              @Override
              protected boolean shouldNotFilterErrorDispatch() {
                return false;
              }

              @Override
              protected void doFilterInternal(
                  HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                  throws ServletException, IOException {
                // On the lending port the 404 is decided here, before the token is read, for a
                // pod that lends nothing as for a request that is no lending's: written within
                // Spring Security's chain, it would carry that chain's headers
                boolean notFound =
                    lendingGate.onPort(request)
                        ? !lends(admissions.get()) || !lendingGate.provenAtTheEntry(request)
                        : LendingGate.atTheEntry(request);
                if (notFound) {
                  LendingGate.notFound(response);
                  return;
                }
                chain.doFilter(request, response);
              }
            });
    registration.setOrder(ORDER);
    return registration;
  }

  /** Whether the pod lends from a version at all; without its admission, it lends nothing. */
  private static boolean lends(AirlockAdmissionService admission) {
    return admission != null && admission.lender().isPresent();
  }

  /**
   * Whether the pod has a lending directory, and so the lending port and its entry. The directory
   * is read, never substituted into an expression: a quote in the value would otherwise break the
   * start or run as SpEL.
   */
  public static final class DirectorySet implements Condition {
    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
      String dir = context.getEnvironment().getProperty("aisolate.lending.dir");
      return dir != null && !dir.isBlank();
    }
  }
}
