package com.reportix.aisolate.airlock.infrastructure.config;

import io.micrometer.common.KeyValue;
import org.springframework.http.server.observation.DefaultServerRequestObservationConvention;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.stereotype.Component;

/**
 * The server span of each request as Spring MVC observes it, but for {@code http.url}: the route
 * the request matched, {@code UNKNOWN} when none did, and never the request's path, which Spring's
 * own convention puts there. A history request's path holds the conversation's id, and a span
 * leaves the pod. The span's name and its other tags were the route already. Spring Boot's
 * observation of Spring MVC takes this convention in place of its own.
 */
@Component
public class RouteOnlyObservationConvention extends DefaultServerRequestObservationConvention {

  private static final String HTTP_URL = "http.url";

  @Override
  protected KeyValue httpUrl(ServerRequestObservationContext context) {
    String route = context.getPathPattern();
    return KeyValue.of(HTTP_URL, route == null ? "UNKNOWN" : route);
  }
}
