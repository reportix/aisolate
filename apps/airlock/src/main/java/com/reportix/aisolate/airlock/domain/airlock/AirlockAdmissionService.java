package com.reportix.aisolate.airlock.domain.airlock;

import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.config.DiscoveredAirlock;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

/**
 * Gate 2: may this validated token use this airlock version at all? Runs before anything is written
 * to the response, so an unknown version or a token whose roles its airlock does not list still
 * gets a status code and a problem document. The admission itself is {@link
 * Principal#admissionFailure}: its space's roles and its own, its callers and its machine clients,
 * no role among them; the tool server repeats it on its own reading of the token. Discovery shows
 * each token the airlocks that would admit it.
 */
@Service
@RequiredArgsConstructor
public class AirlockAdmissionService {

  private final AirlockCatalog airlocks;
  private final IdentityProperties properties;
  private final AuditLog auditLog;
  private final ExchangeTracing tracing;

  /**
   * @param userToken the validated bearer token of the end user, as Spring Security decoded it
   * @param question what the caller asked, for the audit line of a refusal; never read otherwise
   * @param conversation the conversation the request named, null when it named none: for the audit
   *     line of a refusal, which names it as an exchange's does; never read otherwise
   * @throws AuditUnavailableException the pod cannot keep another audit line (503): failing closed,
   *     nothing is admitted, a refusal included
   * @throws AirlockNotFoundException no such airlock version in this space (404)
   * @throws ForbiddenException the airlock admits none of the token's roles or not the calling
   *     client (403); one {@code refusal} line is written to the audit trail first
   */
  public AirlockDefinition admit(
      String spaceId,
      String airlockId,
      String version,
      Jwt userToken,
      String question,
      String conversation) {
    return tracing.admission(
        span -> admit(spaceId, airlockId, version, userToken, question, conversation, span));
  }

  private AirlockDefinition admit(
      String spaceId,
      String airlockId,
      String version,
      Jwt userToken,
      String question,
      String conversation,
      ExchangeTracing.Admission span) {
    if (!auditLog.accepting()) {
      throw new AuditUnavailableException();
    }
    Instant began = Instant.now();
    AirlockDefinition airlock =
        airlocks
            .findAirlock(airlockId, version)
            .filter(found -> found.spaceId().equals(spaceId))
            .orElseThrow(
                () -> new AirlockNotFoundException(spaceId + "/" + airlockId + "/" + version));
    Principal user = Principal.of(userToken.getClaims(), properties.rolesClaim());
    span.asked(airlock, user.azp());
    Optional<Principal.AdmissionFailure> failure =
        user.admissionFailure(
            airlock.access().roles(), airlock.access().callers(), airlock.access().clients());
    if (failure.isPresent()) {
      String reason = failure.get().name().toLowerCase(Locale.ROOT);
      span.refused(reason);
      auditLog.record(
          AuditEvent.refusal(
              began,
              tracing.traceId(),
              airlock.spaceId(),
              airlock.id(),
              airlock.version(),
              airlock.revision(),
              user.email() != null ? user.email() : user.sub(),
              user.azp(),
              conversation,
              question,
              reason,
              Duration.between(began, Instant.now()).toMillis()));
      throw new ForbiddenException(
          airlock.spaceId()
              + "/"
              + airlock.id()
              + " does not admit "
              + (failure.get() == Principal.AdmissionFailure.ROLE
                  ? "roles " + new TreeSet<>(user.roles()) + " from client " + user.azp()
                  : "client " + user.azp()));
    }
    return airlock;
  }

  /**
   * The airlocks this token may use, each with all its versions by label and the endpoint a chat
   * client posts to; an airlock that refuses it stays hidden, like an unknown one, and one before
   * its first deploy is listed with none.
   */
  public List<AirlockSummaryDTO> listAdmittedAirlocks(Map<String, Object> claims) {
    Principal user = Principal.of(claims, properties.rolesClaim());
    return airlocks.listAirlocks().stream()
        .filter(airlock ->
            user.admissionFailure(airlock.roles(), airlock.callers(), airlock.clients()).isEmpty())
        .map(airlock ->
            new AirlockSummaryDTO(
                airlock.id(),
                airlock.space(),
                airlock.name(),
                airlock.description(),
                airlock.versions().stream().map(version -> summarize(airlock, version)).toList()))
        .toList();
  }

  private AirlockSummaryDTO.Version summarize(
      DiscoveredAirlock airlock, DiscoveredAirlock.Version version) {
    return new AirlockSummaryDTO.Version(
        version.version(),
        version.description(),
        properties.chatEndpoint(airlock.space(), airlock.id(), version.version()),
        version.tools());
  }
}
