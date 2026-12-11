package com.reportix.aisolate.airlock.domain.airlock;

import com.reportix.aisolate.airlock.domain.chat.ExchangeTracing;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditEvent;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditKeyUnavailableException;
import com.reportix.aisolate.airlock.domain.chat.audit.AuditLog;
import com.reportix.aisolate.airlock.domain.chat.audit.RequestFormat;
import com.reportix.aisolate.airlock.domain.chat.audit.SealingKey;
import com.reportix.aisolate.airlock.domain.door.DoorRequest;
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
import java.util.function.Function;
import lombok.RequiredArgsConstructor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

/**
 * Gate 2: may this validated token use this airlock version at all? Runs before anything is written
 * to the response, so an unknown version or a token whose roles its airlock does not list still
 * gets a status code and a problem document. The admission itself is {@link
 * Principal#admissionFailure}: its space's roles and its own, its callers and its machine clients,
 * no role among them, and for a draft its testers after those; the tool server repeats it on its
 * own reading of the token. The door to a version's tools is admitted in the same order by {@link
 * Principal#toolCallerAdmissionFailure}, its tool callers in the place of its callers; the lending
 * entry by {@link Principal#lendingAdmissionFailure}, the lending in the place of both lists; a
 * connector's entry by {@link Principal#connectorAdmissionFailure}, a person by role and never a
 * machine client. Discovery shows each token the airlocks whose chat or door would admit it, with
 * the versions it may use, and names a version's door only to a token the door would admit.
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
   * so here it is 404 as an unknown version is, before anything is admitted, refused or written; so
   * is a connector, which is never asked.
   *
   * @param userToken the validated bearer token of the end user, as Spring Security decoded it
   * @param question what the caller asked, for the audit line of a refusal; never read otherwise
   * @param conversation the conversation the request named, null when it named none: for the audit
   *     line of a refusal, which names it as an exchange's does; never read otherwise
   * @param format how the request came, for the audit line of a refusal, which names it as an
   *     exchange's does; never read otherwise
   * @return the version, and the key its exchange's line is sealed with (null when the pod does not
   *     seal, or could not have the key and does not fail closed)
   * @throws AuditUnavailableException the pod cannot keep another audit line (503): failing closed,
   *     nothing is admitted, a refusal included. Its buffer is full, or it seals and cannot have
   *     the asker's key
   * @throws AirlockNotFoundException no such airlock version in this space, a gateway or a
   *     connector (404)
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
      String conversation,
      RequestFormat format) {
    return tracing.admission(span ->
        admit(
            spaceId,
            airlockId,
            version,
            userToken,
            Entrance.CHAT,
            (began, airlock, user, reason, durationMs) ->
                AuditEvent.refusal(
                    began,
                    tracing.traceId(),
                    airlock.spaceId(),
                    airlock.id(),
                    airlock.version(),
                    airlock.revision(),
                    asker(user),
                    user.azp(),
                    conversation,
                    format,
                    question,
                    reason,
                    durationMs),
            span));
  }

  /**
   * A question of the chat endpoint: {@link #admit(String, String, String, Jwt, String, String,
   * RequestFormat)} with {@link RequestFormat#CHAT}.
   */
  public Admitted admit(
      String spaceId,
      String airlockId,
      String version,
      Jwt userToken,
      String question,
      String conversation) {
    return admit(
        spaceId, airlockId, version, userToken, question, conversation, RequestFormat.CHAT);
  }

  /**
   * The door to a version's tools, in the chat's order: the buffer (503), the airlock version,
   * which must also name tool callers (404: an airlock that names none has no door), the asker's
   * audit key (503), then the token by the door's rule (403, {@link
   * Principal#toolCallerAdmissionFailure}): its client among the tool callers, not the callers, a
   * role listed as at the chat, and a draft's testers. Whatever the request's method, a refusal
   * writes one {@code refusal} line, with no question; a refused call names its tool and its
   * arguments, sealed as a chat refusal's question.
   *
   * @param request the request as the door read it, for the line of a refusal; never read otherwise
   * @throws AuditUnavailableException as {@link #admit}
   * @throws AirlockNotFoundException no such airlock version in this space, its airlock names no
   *     tool caller, or the version is a gateway, which runs no tool, or a connector, which is
   *     never asked (404)
   * @throws ForbiddenException the door does not admit the token (403), after its line
   */
  public Admitted admitToTools(
      String spaceId, String airlockId, String version, Jwt userToken, DoorRequest request) {
    return tracing.admission(span ->
        admit(
            spaceId,
            airlockId,
            version,
            userToken,
            Entrance.DOOR,
            (began, airlock, user, reason, durationMs) ->
                AuditEvent.doorRefusal(
                    began,
                    tracing.traceId(),
                    airlock.spaceId(),
                    airlock.id(),
                    airlock.version(),
                    airlock.revision(),
                    asker(user),
                    user.azp(),
                    request.tool(),
                    request.arguments(),
                    reason,
                    durationMs),
            span));
  }

  /**
   * The version this pod lends from: the one version it serves, as a cluster's pod serves one, when
   * it is a chat version, whose entry relays to its MCP server, or a connector, whose entry asks
   * its tool server. Empty when it serves none, several or a gateway, which runs no tool: such a
   * pod lends nothing, whatever its lending directory holds.
   */
  public Optional<AirlockDefinition> lender() {
    List<AirlockDefinition> served = airlocks.served();
    return served.size() == 1 && (served.getFirst().chat() || served.getFirst().connector() != null)
        ? Optional.of(served.getFirst())
        : Optional.empty();
  }

  /**
   * Check 3 of the lending entry alone, for a list or the handshake, which leave no line: whether
   * the lending airlock admits the token by its lending form. No buffer, no key, no line.
   *
   * @param lender the version this pod lends from ({@link #lender})
   */
  public boolean admitsLent(AirlockDefinition lender, Jwt userToken) {
    return lentFailure(lender, Principal.of(userToken.getClaims(), properties.rolesClaim()))
        .isEmpty();
  }

  /**
   * A call at the lending entry, in this order: the buffer (503), the person's audit key (503),
   * then check 3 ({@link Principal#lendingAdmissionFailure}): a role the lending airlock's space or
   * the airlock lists, or a machine client its own {@code clients} lists, and a draft's testers
   * after those. Neither {@code callers} nor {@code toolCallers} is read: the borrowing airlock
   * stands where they would, and the lending team agreed to it whichever client a person used. The
   * buffer and the key come first because the refusal's line is sealed for the person; no line is
   * written here, since the line of a refused call names its tool, its arguments and its borrower,
   * which the entry writes.
   *
   * @param lender the version this pod lends from ({@link #lender})
   * @return the version with the key its lines are sealed with, and why the person is refused: null
   *     when admitted, else {@code role} or {@code tester}
   * @throws AuditUnavailableException the pod cannot keep another line: its buffer is full, or it
   *     seals and cannot have the person's key and fails closed. Nothing is relayed
   */
  public LentAdmission admitLentCall(AirlockDefinition lender, Jwt userToken) {
    return admitCall(
        lender,
        userToken,
        user -> lentFailure(lender, user).map(AirlockAdmissionService::lentReason));
  }

  /**
   * Check 4 of a connector's entry alone, for a list, which leaves no line: whether the connector
   * admits the token by its form ({@link Principal#connectorAdmissionFailure}). No buffer, no key,
   * no line. A token it does not admit is listed no tools, and neither the identity provider nor
   * the tool server is asked.
   *
   * @param connector the connector this pod serves
   */
  public boolean admitsConnector(AirlockDefinition connector, Jwt userToken) {
    return connectorFailure(connector, Principal.of(userToken.getClaims(), properties.rolesClaim()))
        .isEmpty();
  }

  /**
   * A call at a connector's entry, as {@link #admitLentCall}: the buffer (503), the person's audit
   * key (503), then check 4 ({@link Principal#connectorAdmissionFailure}): a role the connector's
   * space or airlock lists, and never a machine client's token. All three come before the exchange,
   * so neither the identity provider nor the tool server learns that a person the connector does
   * not admit tried. No line is written here: the entry writes the refusal's, which names the tool.
   *
   * @param connector the connector this pod serves
   * @return the connector with the key its lines are sealed with, and why the person is refused:
   *     null when admitted, else {@code role} or {@code client}
   * @throws AuditUnavailableException the pod cannot keep another line: its buffer is full, or it
   *     seals and cannot have the person's key and fails closed. Nothing is asked of anyone
   */
  public LentAdmission admitConnectorCall(AirlockDefinition connector, Jwt userToken) {
    return admitCall(
        connector,
        userToken,
        user -> connectorFailure(connector, user).map(AirlockAdmissionService::connectorReason));
  }

  /**
   * A call the lending entry or a connector's admitted or refused for the person.
   *
   * @param refused null when admitted; else a reason the entry's line takes: {@code role} or {@code
   *     tester} at the lending entry, {@code role} or {@code client} at a connector's
   */
  public record LentAdmission(Admitted admitted, String refused) {}

  /**
   * A call at an entry that lends, the one sequence: the buffer, the person's key, then the person
   * by the entry's form, whose reason the span takes when it refuses.
   *
   * @param refusal the entry's reason for refusing the person, empty when it admits them
   */
  private LentAdmission admitCall(
      AirlockDefinition version, Jwt userToken, Function<Principal, Optional<String>> refusal) {
    return tracing.admission(span -> {
      if (!auditLog.accepting()) {
        throw new AuditUnavailableException();
      }
      Principal user = Principal.of(userToken.getClaims(), properties.rolesClaim());
      span.asked(version, user.azp());
      SealingKey key;
      try {
        // The person is the token's sub: an e-mail can change hands, a sub cannot
        key = auditLog.sealingKey(version.spaceId(), version.id(), version.version(), user.sub());
      } catch (AuditKeyUnavailableException unavailable) {
        throw new AuditUnavailableException();
      }
      String refused = refusal.apply(user).orElse(null);
      if (refused != null) {
        span.refused(refused);
      }
      return new LentAdmission(new Admitted(version, key), refused);
    });
  }

  /** The lending form of gate 2: the lending stands where callers and toolCallers would. */
  private static Optional<Principal.AdmissionFailure> lentFailure(
      AirlockDefinition lender, Principal user) {
    return user.lendingAdmissionFailure(
        lender.access().roles(), lender.access().clients(), lender.testers());
  }

  /**
   * The line's reason, of the lending entry's closed set: the lending form consults no caller list,
   * so it never refuses a client, and a reason outside the set would be no line the schema has.
   */
  private static String lentReason(Principal.AdmissionFailure failure) {
    return switch (failure) {
      case ROLE -> "role";
      case TESTER -> "tester";
      case CLIENT -> throw new IllegalStateException("the lending form of gate 2 refused a client");
    };
  }

  /** A connector's form: its space's roles and its airlock's, and its airlock's machine clients. */
  private static Optional<Principal.AdmissionFailure> connectorFailure(
      AirlockDefinition connector, Principal user) {
    return user.connectorAdmissionFailure(connector.access().roles(), connector.access().clients());
  }

  /**
   * The line's reason, of a connector's entry's closed set: a connector is no draft, so it never
   * refuses a tester, and a reason outside the set would be no line the schema has.
   */
  private static String connectorReason(Principal.AdmissionFailure failure) {
    return switch (failure) {
      case ROLE -> "role";
      case CLIENT -> "client";
      case TESTER -> throw new IllegalStateException("a connector's form refused a tester");
    };
  }

  /** The chat and the door, the one sequence: which versions open, whom they let in. */
  private enum Entrance {
    CHAT {
      // A gateway answers on its OpenAI paths alone, and a connector is never asked: neither a
      // question nor a history read reaches either
      @Override
      boolean opens(AirlockDefinition airlock) {
        return airlock.chat();
      }

      @Override
      Optional<Principal.AdmissionFailure> failure(Principal user, AirlockDefinition airlock) {
        return failureOf(airlock, user);
      }

      @Override
      boolean admits(Principal user, DiscoveredAirlock airlock, List<String> testers) {
        return user.admissionFailure(airlock.roles(), airlock.callers(), airlock.clients(), testers)
            .isEmpty();
      }
    },
    DOOR {
      // A gateway runs no tool and no MCP server, and a connector's tools are its tool server's,
      // there to be lent and never asked here: neither has a door, whatever its airlock names
      @Override
      boolean opens(AirlockDefinition airlock) {
        return airlock.chat() && !airlock.access().toolCallers().isEmpty();
      }

      @Override
      Optional<Principal.AdmissionFailure> failure(Principal user, AirlockDefinition airlock) {
        return user.toolCallerAdmissionFailure(
            airlock.access().roles(),
            airlock.access().toolCallers(),
            airlock.access().clients(),
            airlock.testers());
      }

      // No opens() here: an airlock without tool callers admits nobody at the door, so discovery
      // names no door it does not have.
      @Override
      boolean admits(Principal user, DiscoveredAirlock airlock, List<String> testers) {
        return user.toolCallerAdmissionFailure(
                airlock.roles(), airlock.toolCallers(), airlock.clients(), testers)
            .isEmpty();
      }
    };

    /** Whether the version has this entrance at all: one without is unknown here. */
    abstract boolean opens(AirlockDefinition airlock);

    abstract Optional<Principal.AdmissionFailure> failure(
        Principal user, AirlockDefinition airlock);

    /**
     * The same admission on discovery's projection, so a listing never promises what the request
     * would refuse.
     *
     * @param testers a draft's testers; null judges the airlock itself, as a version that is no
     *     draft
     */
    abstract boolean admits(Principal user, DiscoveredAirlock airlock, List<String> testers);
  }

  /** The line of a refusal at one entrance, from what admission knows when it refuses. */
  @FunctionalInterface
  private interface RefusalLine {
    AuditEvent of(
        Instant began, AirlockDefinition airlock, Principal user, String reason, long durationMs);
  }

  private Admitted admit(
      String spaceId,
      String airlockId,
      String version,
      Jwt userToken,
      Entrance entrance,
      RefusalLine refusalLine,
      ExchangeTracing.Admission span) {
    if (!auditLog.accepting()) {
      throw new AuditUnavailableException();
    }
    Instant began = Instant.now();
    AirlockDefinition airlock = served(spaceId, airlockId, version, entrance);
    Principal user = Principal.of(userToken.getClaims(), properties.rolesClaim());
    span.asked(airlock, user.azp());
    SealingKey key;
    try {
      // The person is the token's sub: an e-mail can change hands, a sub cannot
      key = auditLog.sealingKey(airlock.spaceId(), airlock.id(), airlock.version(), user.sub());
    } catch (AuditKeyUnavailableException unavailable) {
      throw new AuditUnavailableException();
    }
    Optional<Principal.AdmissionFailure> failure = entrance.failure(user, airlock);
    if (failure.isPresent()) {
      String reason = reasonOf(failure.get());
      span.refused(reason);
      auditLog.record(
          refusalLine.of(
              began, airlock, user, reason, Duration.between(began, Instant.now()).toMillis()),
          key);
      throw forbidden(airlock, user, failure.get());
    }
    return new Admitted(airlock, key);
  }

  /** The line's user: the e-mail as the token sends it, its sub when it sends none. */
  private static String asker(Principal user) {
    return user.email() != null ? user.email() : user.sub();
  }

  /**
   * H4's checks 3 and 4 for a request of the person's history: the version (404), then the roles,
   * callers and clients, and a draft's testers (403), exactly as a question is admitted: at the
   * chat's entrance, never the door's, since a call at the door belongs to no conversation. No
   * audit key is asked, no line written and the audit buffer not looked at (decision 2): the audit
   * trail records exchanges, and reading one's own history is none, so a trail that cannot keep a
   * line does not keep a person from their history. A gateway and a connector keep no
   * conversations: each is 404 here as an unknown version is, before anything is admitted.
   *
   * @param userToken the validated bearer token of the person, as Spring Security decoded it
   * @return the version asked, its airlock's settings with it
   * @throws AirlockNotFoundException no such airlock version in this space, a gateway or a
   *     connector (404)
   * @throws ForbiddenException the airlock does not admit the token, or the version is a draft and
   *     the token not one of its testers (403)
   */
  public AirlockDefinition admitToHistory(
      String spaceId, String airlockId, String version, Jwt userToken) {
    AirlockDefinition airlock = served(spaceId, airlockId, version, Entrance.CHAT);
    Principal user = Principal.of(userToken.getClaims(), properties.rolesClaim());
    Optional<Principal.AdmissionFailure> failure = Entrance.CHAT.failure(user, airlock);
    if (failure.isPresent()) {
      throw forbidden(airlock, user, failure.get());
    }
    return airlock;
  }

  /**
   * The version this pod serves under that label, in that space, with that entrance, else 404: a
   * version without the entrance is unknown here, a gateway and a connector at the chat and at the
   * door among them.
   */
  private AirlockDefinition served(
      String spaceId, String airlockId, String version, Entrance entrance) {
    return airlocks
        .findAirlock(airlockId, version)
        .filter(found -> found.spaceId().equals(spaceId))
        .filter(entrance::opens)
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
   * The airlocks this token may use, each with the versions it may use, by label: an airlock or a
   * version is listed when its chat or its door admits the token, and a draft to its testers alone.
   * Every listed chat version has the endpoint a chat client posts to, and the door's where the
   * door admits the token, so a token learns of a door only when it may open it. A gateway is
   * listed as a version of its airlock to whoever its airlock admits as at the chat, with its
   * OpenAI base URL and its models, and no door: a token only the door admits does not see it. An
   * airlock that refuses the token at both stays hidden, like an unknown one, and so does one whose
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

  /** At either entrance. */
  private static boolean admits(Principal user, DiscoveredAirlock airlock, List<String> testers) {
    return Entrance.CHAT.admits(user, airlock, testers)
        || Entrance.DOOR.admits(user, airlock, testers);
  }

  /**
   * A chat version at either entrance; a gateway, which has no door, as its OpenAI paths admit: the
   * chat's rule ({@link #failureOf}).
   */
  private static boolean admitsVersion(
      Principal user, DiscoveredAirlock airlock, DiscoveredAirlock.Version version) {
    return version.models() != null
        ? Entrance.CHAT.admits(user, airlock, version.testers())
        : admits(user, airlock, version.testers());
  }

  /** Empty when the airlock has versions and the token may ask none of them. */
  private Optional<AirlockSummaryDTO> summarize(DiscoveredAirlock airlock, Principal user) {
    List<AirlockSummaryDTO.Version> versions =
        airlock.versions().stream()
            .filter(version -> admitsVersion(user, airlock, version))
            .map(version -> summarize(airlock, version, user))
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
   * them, by a controller older than gateways among others, is a chat version. A chat version has
   * the chat's endpoint whichever entrance admits the token, as every version had it before the
   * door: a client reads one shape, and the chat's own admission still decides a question.
   */
  private AirlockSummaryDTO.Version summarize(
      DiscoveredAirlock airlock, DiscoveredAirlock.Version version, Principal user) {
    if (version.models() != null) {
      return new AirlockSummaryDTO.Version(
          version.version(),
          version.description(),
          AirlockSummaryDTO.Version.GATEWAY,
          properties.gatewayEndpoint(airlock.space(), airlock.id(), version.version()),
          null,
          null,
          version.models());
    }
    return new AirlockSummaryDTO.Version(
        version.version(),
        version.description(),
        AirlockSummaryDTO.Version.CHAT,
        properties.chatEndpoint(airlock.space(), airlock.id(), version.version()),
        version.tools(),
        Entrance.DOOR.admits(user, airlock, version.testers())
            ? properties.toolsEndpoint(airlock.space(), airlock.id(), version.version())
            : null,
        null);
  }
}
