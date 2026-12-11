package com.reportix.aisolate.identity;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * The end user as the validated token describes them, as far as AIsolate needs: who is calling
 * ({@code azp}), the roles an airlock admits by, and the e-mail a draft admits its testers by, a
 * developer handler may filter with and the audit trail records. Built only from verified claims
 * (plus, on the tool server, the plugin's identity join), never from the request body, tool
 * arguments or the prompt.
 *
 * @param attributes what a row filter may compare with as {@code principal.<name>}: {@code sub},
 *     {@code email}, and the plugin's identity attribute when the join found a row
 */
public record Principal(
    String sub, Set<String> roles, String azp, String email, Map<String, Object> attributes) {

  /** Where Keycloak puts realm roles: the default of {@code aisolate.roles-claim}. */
  public static final String DEFAULT_ROLES_CLAIM = "realm_access.roles";

  public Principal {
    attributes = Map.copyOf(attributes);
  }

  /**
   * Reads identity from validated token claims. The roles claim is a dot path, {@code
   * aisolate.roles-claim}; nothing here is IdP-specific.
   */
  public static Principal of(Map<String, Object> claims, String rolesClaim) {
    return of(claims, rolesClaim, null, null);
  }

  /**
   * @param identityAttribute the plugin's name for the identity join's value; null without a join
   * @param identityValue the joined business key; null when the user has no row
   */
  public static Principal of(
      Map<String, Object> claims,
      String rolesClaim,
      String identityAttribute,
      Object identityValue) {
    if (!(claims.get("sub") instanceof String sub) || sub.isBlank()) {
      throw new IllegalArgumentException("token has no sub claim");
    }
    String email = claims.get("email") instanceof String address ? address : null;
    Map<String, Object> attributes = new LinkedHashMap<>();
    attributes.put("sub", sub);
    if (email != null) {
      attributes.put("email", email);
    }
    if (identityAttribute != null && identityValue != null) {
      attributes.put(identityAttribute, identityValue);
    }
    return new Principal(
        sub,
        Set.copyOf(roles(claims, rolesClaim)),
        claims.get("azp") instanceof String azp ? azp : null,
        email,
        attributes);
  }

  public static List<String> roles(Map<String, Object> claims, String rolesClaim) {
    Object node = claims;
    for (String segment : rolesClaim.split("\\.")) {
      if (!(node instanceof Map<?, ?> map)) {
        return List.of();
      }
      node = map.get(segment);
    }
    if (node instanceof List<?> list) {
      return list.stream().filter(String.class::isInstance).map(String.class::cast).toList();
    }
    return node instanceof String single ? List.of(single) : List.of();
  }

  /** Null when the user has no such attribute; the evaluator then denies. */
  public Object attribute(String name) {
    return name == null ? null : attributes.get(name);
  }

  /**
   * What admission found wrong, for the audit trail; the client is told only "forbidden". {@code
   * ROLE} and {@code CLIENT} are gate 2's or the door's, the airlock's own, and the lending form's
   * {@code ROLE} alone; a connector's {@code CLIENT} is a machine client's token, never a calling
   * client's; {@code TESTER} is a draft's: its airlock admits the token, its testers do not list
   * it.
   */
  public enum AdmissionFailure {
    ROLE,
    CLIENT,
    TESTER
  }

  /**
   * Admission, the one place it is decided: gate 2, then a draft's testers.
   *
   * <p>Gate 2. A token without an e-mail whose calling client is one of the airlock's machine
   * clients is admitted (exact, {@code *} is no wildcard; roles and callers are not consulted). Any
   * other token is admitted when one of its roles is one of the airlock's space's roles or its own
   * (exact: the identity provider names roles, {@code *} is no wildcard) and the calling client one
   * of its callers ({@code *} admits any client registered at the identity provider); else why not,
   * the role looked at first. Who holds a role is the identity provider's to decide, so no e-mail
   * is needed.
   *
   * <p>A draft. Of those gate 2 admits, a draft answers its testers alone: the token's e-mail must
   * not be empty and must be one of them, the two compared exactly once {@link Emails#lower} has
   * folded the letters {@code A} to {@code Z} of both, nothing else folded and nothing trimmed;
   * else {@code TESTER}. So a machine client, a token without an e-mail and a token whose e-mail is
   * the empty string are refused by every draft, whatever its testers hold, and a draft with no
   * testers admits nobody. Gate 2 decides first, so a tester the airlock does not admit is refused
   * as anyone else is, with {@code ROLE} or {@code CLIENT}.
   *
   * @param testers a draft's testers by e-mail; null for a version that is no draft, which is why
   *     no overload leaves it out: a caller that forgot the list would open every draft
   */
  public Optional<AdmissionFailure> admissionFailure(
      Collection<String> allowedRoles,
      Collection<String> allowedCallers,
      Collection<String> allowedClients,
      Collection<String> testers) {
    boolean callerListed =
        azp != null && (allowedCallers.contains("*") || allowedCallers.contains(azp));
    Optional<AdmissionFailure> refused =
        isMachineClientOf(allowedClients)
            ? Optional.empty()
            : personAdmissionFailure(allowedRoles, callerListed);
    return refused.or(() -> draftAdmissionFailure(testers));
  }

  /**
   * Admission at the door to an airlock's tools: gate 2 with the airlock's tool callers in the
   * place of its callers, then a draft's testers as at the chat.
   *
   * <p>A token without an e-mail whose calling client is one of the airlock's machine clients is
   * admitted only when that client is one of its tool callers as well, else {@code CLIENT}; roles
   * are not consulted. Any other token needs one of its roles among the airlock's space's roles or
   * its own ({@code ROLE}, looked at first) and its calling client among the tool callers, else
   * {@code CLIENT}. Both client tests are exact: {@code *} is no wildcard among the tool callers,
   * so an agent is named before it may call. Then a draft's testers, as {@link #admissionFailure},
   * so a draft's door answers its testers alone.
   *
   * @param testers a draft's testers by e-mail; null for a version that is no draft, which is why
   *     no overload leaves it out: a caller that forgot the list would open every draft
   */
  public Optional<AdmissionFailure> toolCallerAdmissionFailure(
      Collection<String> allowedRoles,
      Collection<String> toolCallers,
      Collection<String> allowedClients,
      Collection<String> testers) {
    boolean toolCallerListed = azp != null && toolCallers.contains(azp);
    Optional<AdmissionFailure> refused;
    if (isMachineClientOf(allowedClients)) {
      refused = toolCallerListed ? Optional.empty() : Optional.of(AdmissionFailure.CLIENT);
    } else {
      refused = personAdmissionFailure(allowedRoles, toolCallerListed);
    }
    return refused.or(() -> draftAdmissionFailure(testers));
  }

  /**
   * Admission at the lending entry and of a marked call: gate 2 with the lending in the place of
   * every caller list.
   *
   * <p>The lending is proved before this is asked: by its secret at the entry, by the mark the
   * lending version's airlock pod puts on a call it relays from there. That proof is all a caller
   * list would say of the client a token came through, so the lending airlock's callers and tool
   * callers are not read, and no client is refused. A token without an e-mail whose calling client
   * is one of the lending airlock's own machine clients is admitted (exact, {@code *} is no
   * wildcard; roles not consulted). Any other token is admitted when one of its roles is one of
   * that airlock's space's roles or its own (exact, {@code *} is no wildcard), else {@code ROLE};
   * its calling client is not looked at, and a token without one is judged alike. Then a draft's
   * testers, as {@link #admissionFailure}: {@code TESTER}. It never answers {@code CLIENT}.
   *
   * @param testers a draft's testers by e-mail; null for a version that is no draft, which is why
   *     no overload leaves it out: a caller that forgot the list would open every draft
   */
  public Optional<AdmissionFailure> lendingAdmissionFailure(
      Collection<String> allowedRoles,
      Collection<String> allowedClients,
      Collection<String> testers) {
    // The lending stands where the caller list would: whatever client the token names is listed.
    Optional<AdmissionFailure> refused =
        isMachineClientOf(allowedClients)
            ? Optional.empty()
            : personAdmissionFailure(allowedRoles, true);
    return refused.or(() -> draftAdmissionFailure(testers));
  }

  /**
   * Admission at a connector's entry: a person, by role, and never a machine client.
   *
   * <p>A connector asks the identity provider for a token as the person, so a token without one is
   * refused: a machine client's, no e-mail and a calling client the connector's airlock lists among
   * its machine clients (exact, {@code *} is no wildcard), is {@code CLIENT}, whatever its roles.
   * Any other token is judged as a person, as at every gate: admitted when one of its roles is one
   * of the airlock's space's roles or its own (exact, {@code *} is no wildcard), else {@code ROLE}.
   * A token without an e-mail from a client the airlock does not list is such a person, since some
   * identity providers put no e-mail in their people's access tokens. As for {@link
   * #lendingAdmissionFailure}, the lending stands where the caller lists would, so they are not
   * read and a token without a calling client is judged alike. Never {@code TESTER}: a connector is
   * no draft.
   */
  public Optional<AdmissionFailure> connectorAdmissionFailure(
      Collection<String> allowedRoles, Collection<String> allowedClients) {
    if (isMachineClientOf(allowedClients)) {
      return Optional.of(AdmissionFailure.CLIENT);
    }
    // The lending stands where the caller list would: whatever client the token names is listed.
    return personAdmissionFailure(allowedRoles, true);
  }

  /** A token without an e-mail from one of the airlock's machine clients: exact, no wildcard. */
  private boolean isMachineClientOf(Collection<String> allowedClients) {
    return email == null && azp != null && allowedClients.contains(azp);
  }

  /** Any other token: one of its roles listed, looked at first, then its calling client. */
  private Optional<AdmissionFailure> personAdmissionFailure(
      Collection<String> allowedRoles, boolean clientListed) {
    if (roles.stream().noneMatch(allowedRoles::contains)) {
      return Optional.of(AdmissionFailure.ROLE);
    }
    return clientListed ? Optional.empty() : Optional.of(AdmissionFailure.CLIENT);
  }

  /** Asked only of a token the airlock admits; null testers is a version that is no draft. */
  private Optional<AdmissionFailure> draftAdmissionFailure(Collection<String> testers) {
    return testers == null || isOneOf(testers)
        ? Optional.empty()
        : Optional.of(AdmissionFailure.TESTER);
  }

  private boolean isOneOf(Collection<String> testers) {
    // An empty e-mail is nobody's, whatever the list holds: admission holds on its own inputs, not
    // only behind a loader that refuses a blank tester. The empty string exactly, never isBlank:
    // what white space is differs between Java and Python.
    if (email == null || email.isEmpty()) {
      return false;
    }
    // Folded on both sides by Emails.lower, the letters A to Z alone, then compared exactly.
    // Neither toLowerCase nor equalsIgnoreCase. Their tables are not Python's: Java 25 (Unicode
    // 16.0) lower-cases 27 capitals that Python 3.13 (Unicode 15.1) leaves as they are, so the two
    // runtimes would not admit the same people. And they fold letters that only look like a plain
    // one into it: both languages lower-case the Kelvin sign into k, and equalsIgnoreCase takes a
    // dotless i for an i.
    String asking = Emails.lower(email);
    return testers.stream().anyMatch(tester -> Emails.lower(tester).equals(asking));
  }
}
