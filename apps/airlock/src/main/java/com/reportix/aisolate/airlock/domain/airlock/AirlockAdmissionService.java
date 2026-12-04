package com.reportix.aisolate.airlock.domain.airlock;

import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeyUnavailableException;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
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
   * In this order: the buffer (503), the airlock version (404), the asker's audit key (503), the
   * token's roles and client, then a draft's testers (403). The key is asked once the version is
   * known, since a 404 writes no line, and before the roles, since a refusal's line is sealed for
   * its asker too. A gateway is no version of the chat path: it answers on its OpenAI paths alone,
   * so here it is 404 as an unknown version is, before anything is admitted, refused or written.
   *
   * @param userToken the validated bearer token of the end user, as Spring Security decoded it
   * @param question what the caller asked, for the audit line of a refusal; never read otherwise
   * @param conversation the conversation the request named, null when it named none: for the audit
   *     line of a refusal, which names it as an exchange's does; never read otherwise
   * @return the version, and the key its exchange's line is sealed with (null when the pod does not
   *     seal, or could not have the key and does not fail closed)
   * @throws AuditUnavailableException the pod cannot keep another audit line (503): failing closed,
   *     nothing is admitted, a refusal included. Its buffer is full, or it seals and cannot have
   *     the asker's key
   * @throws AirlockNotFoundException no such airlock version in this space, or a gateway (404)
   * @throws ForbiddenException the airlock admits none of the token's roles or not the calling
   *     client, or the version is a draft and the token not one of its testers (403); one {@code
   *     refusal} line is written to the audit trail first
   */
  public Admitted admit(
      String spaceId,
      String airlockId,
      String version,
      Jwt userToken,
      String question,
      String conversation) {
    return tracing.admission(
        span -> admit(spaceId, airlockId, version, userToken, question, conversation, span));
  }

  private Admitted admit(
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
    AirlockDefinition airlock = served(spaceId, airlockId, version);
    Principal user = Principal.of(userToken.getClaims(), properties.rolesClaim());
    span.asked(airlock, user.azp());
    SealingKey key;
    try {
      // The person is the token's sub: an e-mail can change hands, a sub cannot
      key = auditLog.sealingKey(airlock.spaceId(), airlock.id(), airlock.version(), user.sub());
    } catch (AuditKeyUnavailableException unavailable) {
      throw new AuditUnavailableException();
    }
    Optional<Principal.AdmissionFailure> failure = failureOf(airlock, user);
    if (failure.isPresent()) {
      String reason = reasonOf(failure.get());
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
              Duration.between(began, Instant.now()).toMillis()),
          key);
      throw forbidden(airlock, user, failure.get());
    }
    return new Admitted(airlock, key);
  }

  /**
   * H4's checks 3 and 4 for a request of the person's history: the version (404), then the roles,
   * callers and clients, and a draft's testers (403), exactly as a question is admitted. No audit
   * key is asked, no line written and the audit buffer not looked at (decision 2): the audit trail
   * records exchanges, and reading one's own history is none, so a trail that cannot keep a line
   * does not keep a person from their history. A gateway keeps no conversations: it is 404 here as
   * an unknown version is, before anything is admitted.
   *
   * @param userToken the validated bearer token of the person, as Spring Security decoded it
   * @return the version asked, its airlock's settings with it
   * @throws AirlockNotFoundException no such airlock version in this space, or a gateway (404)
   * @throws ForbiddenException the airlock does not admit the token, or the version is a draft and
   *     the token not one of its testers (403)
   */
  public AirlockDefinition admitToHistory(
      String spaceId, String airlockId, String version, Jwt userToken) {
    AirlockDefinition airlock = served(spaceId, airlockId, version);
    Principal user = Principal.of(userToken.getClaims(), properties.rolesClaim());
    Optional<Principal.AdmissionFailure> failure = failureOf(airlock, user);
    if (failure.isPresent()) {
      throw forbidden(airlock, user, failure.get());
    }
    return airlock;
  }

  /**
   * The chat version this pod serves under that label, in that space, else 404. A gateway is none:
   * it answers on its OpenAI paths alone, and neither a question nor a history read reaches it.
   */
  private AirlockDefinition served(String spaceId, String airlockId, String version) {
    return airlocks
        .findAirlock(airlockId, version)
        .filter(found -> found.spaceId().equals(spaceId))
        .filter(found -> found.gateway() == null)
        .orElseThrow(() -> new AirlockNotFoundException(spaceId + "/" + airlockId + "/" + version));
  }

  /**
   * The airlock's own admission of a token, for a question, a history read and a gateway alike: its
   * space's roles and its own, its callers, its machine clients and a draft's testers ({@link
   * Principal#admissionFailure}). Empty when it admits the token.
   */
  static Optional<Principal.AdmissionFailure> failureOf(AirlockDefinition airlock, Principal user) {
    return user.admissionFailure(
        airlock.access().roles(),
        airlock.access().callers(),
        airlock.access().clients(),
        airlock.testers());
  }

  /** As a refusal's line names it: {@code role}, {@code client} or {@code tester}. */
  static String reasonOf(Principal.AdmissionFailure failure) {
    return failure.name().toLowerCase(Locale.ROOT);
  }

  /** The refusal's reason for the pod's log, which names the airlock and never the person. */
  private static ForbiddenException forbidden(
      AirlockDefinition airlock, Principal user, Principal.AdmissionFailure failure) {
    return new ForbiddenException(
        airlock.spaceId()
            + "/"
            + airlock.id()
            + " does not admit "
            + switch (failure) {
              case ROLE -> "roles " + new TreeSet<>(user.roles()) + " from client " + user.azp();
              case CLIENT -> "client " + user.azp();
              case TESTER ->
                  "client " + user.azp() + ": not a tester of draft " + airlock.version();
            });
  }

  /**
   * The airlocks this token may use, each with the versions it may ask, by label, and the endpoint
   * a chat client posts to: a draft is listed to its testers alone. A gateway is listed as a
   * version of its airlock to whoever its airlock admits, with its OpenAI base URL and its models.
   * An airlock that refuses the token stays hidden, like an unknown one, and so does one whose
   * every version is a draft the token does not test; one before its first deploy is listed with
   * none.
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
            airlock.id(),
            airlock.space(),
            airlock.name(),
            airlock.description(),
            airlock.conversations(),
            versions));
  }

  /**
   * A gateway by its models, which the projection carries for it alone: a version listed without
   * them, by a controller older than gateways among others, is a chat version.
   */
  private AirlockSummaryDTO.Version summarize(
      DiscoveredAirlock airlock, DiscoveredAirlock.Version version) {
    if (version.models() != null) {
      return new AirlockSummaryDTO.Version(
          version.version(),
          version.description(),
          AirlockSummaryDTO.Version.GATEWAY,
          properties.gatewayEndpoint(airlock.space(), airlock.id(), version.version()),
          null,
          version.models());
    }
    return new AirlockSummaryDTO.Version(
        version.version(),
        version.description(),
        AirlockSummaryDTO.Version.CHAT,
        properties.chatEndpoint(airlock.space(), airlock.id(), version.version()),
        version.tools(),
        null);
  }
}
