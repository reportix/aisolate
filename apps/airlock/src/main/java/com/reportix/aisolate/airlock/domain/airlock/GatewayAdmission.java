package com.reportix.aisolate.airlock.domain.airlock;

import static com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal.ON_BEHALF_OF_INVALID;
import static com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal.ON_BEHALF_OF_PERSON;
import static com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal.ON_BEHALF_OF_UNLISTED;

import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeyUnavailableException;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import com.reportix.aisolate.airlock.domain.gateway.Asker;
import com.reportix.aisolate.airlock.domain.gateway.GatewayRefusal;
import com.reportix.aisolate.identity.IdentityProperties;
import com.reportix.aisolate.identity.Principal;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

/**
 * Who may ask a gateway, and who its lines name. The bearer is the person's token, admitted as a
 * question is ({@link AirlockAdmissionService#failureOf}); or a machine client's that the gateway's
 * {@code onBehalfOf} lists, naming the person in {@value #ON_BEHALF_OF}, whose admission is then
 * the client's.
 *
 * <p>A refusal is the token's: its line names the token's own identity and is sealed with the
 * token's key, never the person a client named, so no key is made for a subject whose request was
 * turned away. It records the reason alone: no question, and nothing of the body or the header.
 *
 * <p>A development install's pod ({@code platform.audit.text: clear}) asks for no key, the token's
 * or the person's: it writes every line in clear, as its airlock pods do.
 */
@Service
@RequiredArgsConstructor
public class GatewayAdmission {

  /** The header in which a client names the person it asks for. */
  public static final String ON_BEHALF_OF = "AIsolate-On-Behalf-Of";

  /**
   * OpenID Connect's bound on a {@code sub}: 1 to 255 visible ASCII characters, which also passes
   * the key directory's rule for a subject.
   */
  private static final Pattern SUBJECT = Pattern.compile("[\\x21-\\x7E]{1,255}");

  /** The message of every 403: the reason stays in the line. */
  private static final String FORBIDDEN = "forbidden";

  private final AirlockCatalog airlocks;
  private final IdentityProperties properties;
  private final AuditLog auditLog;
  private final ExchangeTracing tracing;

  /**
   * A request a gateway admitted.
   *
   * @param caller the token's own identity, which a refusal names
   * @param person who the request's two lines name and whose key seals them: the caller, unless a
   *     client named the person
   * @param callerKey the caller's key, which a refusal is sealed with; null in a development
   *     install's pod, which seals nothing, and when the key could not be had and the pod does not
   *     fail closed
   * @param began when admission began, which a line's duration counts from
   */
  public record Admission(
      AirlockDefinition gateway, Asker caller, Asker person, SealingKey callerKey, Instant began) {}

  /**
   * In this order: the buffer (503); the path's version, a gateway of this pod (404); the pod has
   * an ingest (503: a gateway's lines go to the backend or are not written, so without one it
   * answers nobody); the token's key, unless the pod writes in clear (503); then the header, or
   * without one the airlock's admission (403 or 400). Nothing before the key writes a line; every
   * refusal after it writes one.
   *
   * <p>With the header, who sent it is judged first, then what it holds, so a caller that may name
   * nobody learns nothing of the value: beside a person's own token, one with an e-mail, it is 400
   * {@code on_behalf_of_person}; from a client {@code onBehalfOf} does not list, 403 {@code
   * on_behalf_of_unlisted}; naming no one subject, 400 {@code on_behalf_of_invalid}.
   *
   * @param onBehalfOf the header's value; null without the header
   * @throws AuditUnavailableException the buffer is full, the pod has no ingest, or failing closed
   *     the token's key cannot be had (503); no line
   * @throws AirlockNotFoundException no gateway of this pod at this path (404); no line
   * @throws GatewayRefusal turned away, its line written
   */
  public Admission admit(
      String space, String airlock, String version, Jwt token, String onBehalfOf) {
    return tracing.admission(span -> admit(space, airlock, version, token, onBehalfOf, span));
  }

  private Admission admit(
      String space,
      String airlock,
      String version,
      Jwt token,
      String onBehalfOf,
      ExchangeTracing.Admission span) {
    if (!auditLog.accepting()) {
      throw new AuditUnavailableException();
    }
    Instant began = Instant.now();
    AirlockDefinition gateway =
        airlocks
            .findAirlock(airlock, version)
            .filter(found -> found.spaceId().equals(space))
            .filter(found -> found.gateway() != null)
            .orElseThrow(() -> new AirlockNotFoundException(space + "/" + airlock + "/" + version));
    if (!auditLog.hasIngest()) {
      throw new AuditUnavailableException();
    }
    Principal user = Principal.of(token.getClaims(), properties.rolesClaim());
    span.asked(gateway, user.azp());
    Asker caller = Asker.ofToken(user.sub(), user.email(), user.azp());
    Admission admitted =
        new Admission(gateway, caller, caller, sealingKey(gateway, caller.subject()), began);
    if (onBehalfOf == null) {
      Optional<Principal.AdmissionFailure> failure =
          AirlockAdmissionService.failureOf(gateway, user);
      if (failure.isPresent()) {
        throw refused(admitted, AirlockAdmissionService.reasonOf(failure.get()), FORBIDDEN, span);
      }
      return admitted;
    }
    // A token with an e-mail is a person's, as admission tells a machine client by the lack of one
    if (user.email() != null) {
      throw refused(
          admitted,
          ON_BEHALF_OF_PERSON,
          ON_BEHALF_OF + ": a person's own token names no one else",
          span);
    }
    if (user.azp() == null || !gateway.gateway().onBehalfOf().contains(user.azp())) {
      throw refused(admitted, ON_BEHALF_OF_UNLISTED, FORBIDDEN, span);
    }
    if (!SUBJECT.matcher(onBehalfOf).matches()) {
      throw refused(
          admitted,
          ON_BEHALF_OF_INVALID,
          ON_BEHALF_OF + ": not one subject of 1 to 255 visible ASCII characters",
          span);
    }
    return new Admission(
        gateway, caller, Asker.namedBy(user.azp(), onBehalfOf), admitted.callerKey(), began);
  }

  /** Admission's own refusal, its line written, for admission to throw. */
  private GatewayRefusal refused(
      Admission admitted, String reason, String message, ExchangeTracing.Admission span) {
    span.refused(reason);
    GatewayRefusal refusal = new GatewayRefusal(reason, null, message);
    record(admitted, refusal);
    return refusal;
  }

  /**
   * The refusal's line: the readable facts and the reason, of the caller's own identity and sealed
   * with its key, no question, no {@code asserted_by}, and nothing of what the caller sent, its
   * {@link GatewayRefusal#param()} included.
   *
   * @return {@code refusal} itself, for its caller to throw: {@code throw admission.refuse(…)}
   */
  public GatewayRefusal refuse(Admission admission, GatewayRefusal refusal) {
    record(admission, refusal);
    return refusal;
  }

  private void record(Admission admission, GatewayRefusal refusal) {
    AirlockDefinition gateway = admission.gateway();
    auditLog.record(
        AuditEvent.refusal(
            admission.began(),
            tracing.traceId(),
            gateway.spaceId(),
            gateway.id(),
            gateway.version(),
            gateway.revision(),
            admission.caller().user(),
            admission.caller().client(),
            null,
            null,
            refusal.reason(),
            Duration.between(admission.began(), Instant.now()).toMillis()),
        admission.callerKey());
  }

  /**
   * The key the request's two lines are sealed with: the person's. Asked once the body passed, so
   * no key is made for a subject whose request was turned away; a subject no token has shown gets
   * one within the key directory's limit on new keys.
   *
   * @return the caller's key when no one was named; null in a development install's pod, which asks
   *     for none, and when the key could not be had and the pod does not fail closed
   * @throws AuditUnavailableException failing closed, the key cannot be had (503)
   */
  public SealingKey personKey(Admission admission) {
    if (admission.person().assertedBy() == null) {
      return admission.callerKey();
    }
    return sealingKey(admission.gateway(), admission.person().subject());
  }

  private SealingKey sealingKey(AirlockDefinition gateway, String subject) {
    try {
      return auditLog.sealingKey(gateway.spaceId(), gateway.id(), gateway.version(), subject);
    } catch (AuditKeyUnavailableException unavailable) {
      throw new AuditUnavailableException();
    }
  }
}
