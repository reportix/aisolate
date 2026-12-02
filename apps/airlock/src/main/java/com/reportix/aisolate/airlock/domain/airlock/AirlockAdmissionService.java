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
 * no role among them, and for a draft its testers after those; the tool server repeats it on its
 * own reading of the token. Discovery shows each token the airlocks that would admit it, with the
 * versions it may ask.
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
   * @throws AuditUnavailableException the pod cannot keep another audit line (503): failing closed,
   *     nothing is admitted, a refusal included
   * @throws AirlockNotFoundException no such airlock version in this space (404)
   * @throws ForbiddenException the airlock admits none of the token's roles or not the calling
   *     client, or the version is a draft and the token not one of its testers (403); one {@code
   *     refusal} line is written to the audit trail first
   */
  public AirlockDefinition admit(
      String spaceId, String airlockId, String version, Jwt userToken, String question) {
    return tracing.admission(span -> admit(spaceId, airlockId, version, userToken, question, span));
  }

  private AirlockDefinition admit(
      String spaceId,
      String airlockId,
      String version,
      Jwt userToken,
      String question,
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
            airlock.access().roles(),
            airlock.access().callers(),
            airlock.access().clients(),
            airlock.testers());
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
              question,
              reason,
              Duration.between(began, Instant.now()).toMillis()));
      throw new ForbiddenException(
          airlock.spaceId()
              + "/"
              + airlock.id()
              + " does not admit "
              + switch (failure.get()) {
                case ROLE -> "roles " + new TreeSet<>(user.roles()) + " from client " + user.azp();
                case CLIENT -> "client " + user.azp();
                case TESTER ->
                    "client " + user.azp() + ": not a tester of draft " + airlock.version();
              });
    }
    return airlock;
  }

  /**
   * The airlocks this token may use, each with the versions it may ask, by label, and the endpoint
   * a chat client posts to: a draft is listed to its testers alone. An airlock that refuses the
   * token stays hidden, like an unknown one, and so does one whose every version is a draft the
   * token does not test; one before its first deploy is listed with none.
   */
  public List<AirlockSummaryDTO> listAdmittedAirlocks(Map<String, Object> claims) {
    Principal user = Principal.of(claims, properties.rolesClaim());
    return airlocks.listAirlocks().stream()
        // The airlock itself first, as a version that is no draft is judged
        .filter(airlock -> admits(user, airlock, null))
        .map(airlock -> summarize(airlock, user))
        .flatMap(Optional::stream)
        .toList();
  }

  private static boolean admits(Principal user, DiscoveredAirlock airlock, List<String> testers) {
    return user.admissionFailure(airlock.roles(), airlock.callers(), airlock.clients(), testers)
        .isEmpty();
  }

  /** Empty when the airlock has versions and the token may ask none of them. */
  private Optional<AirlockSummaryDTO> summarize(DiscoveredAirlock airlock, Principal user) {
    List<AirlockSummaryDTO.Version> versions =
        airlock.versions().stream()
            .filter(version -> admits(user, airlock, version.testers()))
            .map(version -> summarize(airlock, version))
            .toList();
    if (versions.isEmpty() && !airlock.versions().isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        new AirlockSummaryDTO(
            airlock.id(), airlock.space(), airlock.name(), airlock.description(), versions));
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
