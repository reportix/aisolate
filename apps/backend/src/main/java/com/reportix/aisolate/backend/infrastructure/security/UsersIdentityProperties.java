package com.reportix.aisolate.backend.infrastructure.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The users' identity provider, whose tokens the conversation endpoints of the ingest port check;
 * never the API's ({@code aisolate.users.*}).
 *
 * @param issuerUri the issuer a person's token must name, the one the airlock pods admit
 * @param jwkSetUri where its keys are fetched; blank: discovered from the issuer
 */
@ConfigurationProperties("aisolate.users")
public record UsersIdentityProperties(String issuerUri, String jwkSetUri) {}
