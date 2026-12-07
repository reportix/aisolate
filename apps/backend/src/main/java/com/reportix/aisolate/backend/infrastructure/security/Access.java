package com.reportix.aisolate.backend.infrastructure.security;

import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.domain.builder.BuildSpaceDTO;
import com.reportix.aisolate.backend.domain.space.NotBuilderException;
import com.reportix.aisolate.backend.domain.space.NotDeveloperException;
import com.reportix.aisolate.backend.domain.space.Space;
import com.reportix.aisolate.backend.domain.space.SpaceRepository;
import com.reportix.aisolate.identity.Emails;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;

/**
 * Who may do what, as GitLab's groups decide it: the platform admin (realm role {@code
 * aisolate-admin}) everything everywhere; a space's developers, named by e-mail on the space, its
 * airlocks and deploys; the auditor the audit. Developer is the space's list, not the token's: the
 * admin makes anyone with a sign-in a developer of a space. Every endpoint names one of these
 * expressions (ArchitectureTest).
 *
 * <p>A space's builders are a second list on the space, by e-mail too. Being on it opens the
 * building endpoints of that space ({@link #BUILDER}, {@link #RECORD_READER}) and nothing else: no
 * other check here asks who builds, so a builder who is no developer passes none of them, and
 * {@link #visible} shows them no space.
 *
 * <p>An airlock's lending and the record of it are read by the admin, the auditor, who reads no
 * airlock otherwise, and the space's developers ({@link #LENDING_READER}). A builder of the space
 * is refused them, as any other caller is.
 *
 * <p>The openings of a person's audit text ask for roles of their own, which the admin's does not
 * answer for: the auditor requests for any space and a space's developer for that space ({@link
 * #OPENING_REQUESTER}), the approver decides ({@link #APPROVER}) and reads no audit line, those two
 * and the admin read every opening and the record ({@link #OPENINGS_READER}), and a requester who
 * is none of them reads their own and the events of their own ({@link #OWN_OPENINGS_READER}).
 *
 * <p>The checks that read every space ({@link #developerAnywhere}, {@link #developedSpaces}, so the
 * audit, trace and metrics reads, and {@link #openingRequester}, so the openings' endpoints) list
 * them once per request: a handler runs one such check in its {@code @PreAuthorize} and again in
 * its body.
 */
@Component("access")
@RequiredArgsConstructor
public class Access {

  /**
   * Creating and editing a space, its developers, roles, LLM and data sources; resetting the
   * install.
   */
  public static final String ADMIN = "hasRole('AISOLATE_ADMIN')";

  /** Everything in the space {@code spaceId} but the space's own parts. */
  public static final String DEVELOPER = "@access.developer(#spaceId)";

  /** The admin and a developer of any space: the global LLMs and data sources, Monitoring. */
  public static final String DEVELOPER_ANYWHERE = "@access.developerAnywhere()";

  /** The admin and the auditor read all of it, a developer the events of their spaces. */
  public static final String AUDIT_READER = "@access.auditReader()";

  /**
   * Building in the space {@code spaceId}: the admin, its developers and its builders. The building
   * endpoints alone name it (ArchitectureTest).
   */
  public static final String BUILDER = "@access.builder(#spaceId)";

  /** The record of the versions of the space {@code spaceId}: those, and the auditor. */
  public static final String RECORD_READER = "@access.recordReader(#spaceId)";

  /**
   * An airlock's lending and the record of it (section 7.4 of the lending design): the admin, the
   * auditor and a developer of the space {@code spaceId}.
   */
  public static final String LENDING_READER = "@access.lendingReader(#spaceId)";

  /** Requests an opening: the auditor, for any space; a space's developer, for that space. */
  public static final String OPENING_REQUESTER = "@access.openingRequester()";

  /** Decides a request: realm role aisolate-audit-approver. */
  public static final String APPROVER = "hasRole('AISOLATE_AUDIT_APPROVER')";

  /** Reads openings and their record: the admin, the auditor, the approver. */
  public static final String OPENINGS_READER = "@access.openingsReader()";

  /**
   * Reads openings: those {@link #OPENINGS_READER} admits, every one; a requester who is none of
   * them, their own and the events of their own, which the service tells.
   */
  public static final String OWN_OPENINGS_READER =
      "@access.openingsReader() or @access.openingRequester()";

  /** Anyone signed in; the answer holds only what they may see. */
  public static final String SIGNED_IN = "isAuthenticated()";

  private static final String ADMIN_AUTHORITY = "ROLE_AISOLATE_ADMIN";
  private static final String AUDITOR_AUTHORITY = "ROLE_AISOLATE_AUDITOR";
  private static final String APPROVER_AUTHORITY = "ROLE_AISOLATE_AUDIT_APPROVER";

  /** The request attribute holding the spaces a request has listed. */
  private static final String LISTED = Access.class.getName() + ".spaces";

  private final SpaceRepository spaces;

  public boolean admin() {
    return has(ADMIN_AUTHORITY);
  }

  /**
   * The auditor (realm role {@code aisolate-auditor}): reads the audit and the record of every
   * space, and requests, withdraws and closes openings of a person's audit text ({@link
   * #openingRequester}); it changes nothing else. The admin's role does not answer for it.
   */
  public boolean auditor() {
    return has(AUDITOR_AUTHORITY);
  }

  /**
   * The approver (realm role {@code aisolate-audit-approver}): decides requests to read a person's
   * audit text, and reads no audit line. The admin's role does not answer for it.
   */
  public boolean approver() {
    return has(APPROVER_AUTHORITY);
  }

  /**
   * Who may request an opening: the auditor's role itself, and a developer of a space by its list
   * ({@link #requestsFor}). The admin's role answers for neither, so the admin, who reads what the
   * auditor reads and every space's audit, requests nothing, even where a space's list names them:
   * the AIsolate UI shows the admin as admin in every space.
   */
  public boolean openingRequester() {
    return auditor() || (!admin() && listed().stream().anyMatch(this::develops));
  }

  /**
   * Whether the caller requests for the space {@code spaceId} as a developer of it: its list names
   * them and they are not the admin. A space that does not exist names nobody.
   */
  public boolean requestsFor(String spaceId) {
    return !admin() && find(spaceId).map(this::develops).orElse(false);
  }

  /** Who reads the openings and their record: the admin, the auditor and the approver. */
  public boolean openingsReader() {
    return admin() || auditor() || approver();
  }

  /**
   * @throws NotDeveloperException neither the admin nor a developer of it, a space that does not
   *     exist included, so a refusal says nothing about which do
   */
  public boolean developer(String spaceId) {
    if (admin() || find(spaceId).map(this::develops).orElse(false)) {
      return true;
    }
    throw new NotDeveloperException(spaceId);
  }

  /**
   * @throws NotBuilderException none of the admin, a developer and a builder of it, a space that
   *     does not exist included, so a refusal says nothing about which do
   */
  public boolean builder(String spaceId) {
    if (admin() || find(spaceId).map(this::developsOrBuilds).orElse(false)) {
      return true;
    }
    throw new NotBuilderException(spaceId);
  }

  /**
   * @throws NotBuilderException none of those {@link #builder} admits nor the auditor, refused as
   *     it refuses
   */
  public boolean recordReader(String spaceId) {
    if (admin()
        || has(AUDITOR_AUTHORITY)
        || find(spaceId).map(this::developsOrBuilds).orElse(false)) {
      return true;
    }
    throw new NotBuilderException(spaceId);
  }

  /**
   * The admin, the auditor and a developer of the space; refused as developer refuses.
   *
   * @throws NotDeveloperException none of those, a space that does not exist included: the refusal
   *     {@link #developer} gives the same caller, so it says nothing about which spaces exist, and
   *     a builder of the space, who passes {@link #recordReader}, is refused here
   */
  public boolean lendingReader(String spaceId) {
    if (admin() || auditor() || find(spaceId).map(this::develops).orElse(false)) {
      return true;
    }
    throw new NotDeveloperException(spaceId);
  }

  /**
   * Whether the caller is told what of a lending's record of the space they have not seen yet, and
   * has what they were shown kept: a developer of the space by its list who is neither the admin,
   * whom the AIsolate UI shows as admin in every space, nor the auditor, and whose token carries an
   * e-mail ({@link #callerEmail}), under which it is kept. The admin's role and the auditor's
   * answer first, even where the list names them: each reads the record as stored and marks
   * nothing. A developer whose token carries no e-mail reads the record as a developer does, with
   * nothing marked.
   */
  public boolean readsAsDeveloper(String spaceId) {
    return !admin()
        && !auditor()
        && callerEmail() != null
        && find(spaceId).map(this::develops).orElse(false);
  }

  public boolean developerAnywhere() {
    return admin() || listed().stream().anyMatch(this::develops);
  }

  public boolean auditReader() {
    return has(AUDITOR_AUTHORITY) || developerAnywhere();
  }

  /** The spaces the caller sees, each with their role in it: all for the admin. */
  public List<Space> visible(List<Space> all) {
    return all.stream().map(this::withCallerRole).filter(s -> s.callerRole() != null).toList();
  }

  /** {@code admin}, {@code developer}, or null for whoever may not open it in the AIsolate UI. */
  public Space withCallerRole(Space space) {
    return space.withCallerRole(admin() ? Space.ADMIN : develops(space) ? Space.DEVELOPER : null);
  }

  /**
   * The spaces the caller builds in, each with their role in it and no more of it than the building
   * pages show: every space for the admin, those they develop, and those that list them as a
   * builder. One a space lists as both is its developer.
   */
  public List<BuildSpaceDTO> buildSpaces(List<Space> all) {
    List<BuildSpaceDTO> theirs = new ArrayList<>();
    for (Space space : all) {
      String role = buildRole(space);
      if (role != null) {
        theirs.add(BuildSpaceDTO.of(space, role));
      }
    }
    return List.copyOf(theirs);
  }

  private String buildRole(Space space) {
    if (admin()) {
      return Space.ADMIN;
    }
    return develops(space) ? Space.DEVELOPER : builds(space) ? Space.BUILDER : null;
  }

  /** Whether the caller may do in the space what its developers do: they, and the admin. */
  public boolean developsOrAdmin(Space space) {
    return admin() || develops(space);
  }

  /** The spaces whose audit the caller reads; null for every space (the admin, the auditor). */
  public List<String> auditedSpaces() {
    return has(AUDITOR_AUTHORITY) ? null : developedSpaces();
  }

  /** The spaces whose traces the caller reads; null for every space (the admin). */
  public List<String> developedSpaces() {
    return admin() ? null : listed().stream().filter(this::develops).map(Space::id).toList();
  }

  /**
   * The spaces, listed once per request when a request is bound; a plain query for work outside
   * one. Staleness within a request is harmless: only the admin handlers change spaces, and the
   * admin reads none.
   */
  private List<Space> listed() {
    RequestAttributes request = RequestContextHolder.getRequestAttributes();
    if (request == null) {
      return spaces.list();
    }
    if (request.getAttribute(LISTED, RequestAttributes.SCOPE_REQUEST) instanceof Listed memo) {
      return memo.spaces();
    }
    List<Space> all = spaces.list();
    request.setAttribute(LISTED, new Listed(all), RequestAttributes.SCOPE_REQUEST);
    return all;
  }

  /**
   * One space: from the request's list when it has already listed them, else a query of that one,
   * so a plain developer endpoint stays one lookup instead of reading every space.
   */
  private Optional<Space> find(String spaceId) {
    RequestAttributes request = RequestContextHolder.getRequestAttributes();
    if (request != null
        && request.getAttribute(LISTED, RequestAttributes.SCOPE_REQUEST) instanceof Listed memo) {
      return memo.spaces().stream().filter(s -> s.id().equals(spaceId)).findFirst();
    }
    return spaces.find(spaceId);
  }

  /** The request attribute's value; a record, so an empty list is a value, not an absence. */
  private record Listed(List<Space> spaces) {}

  private boolean develops(Space space) {
    return space.develops(email());
  }

  // By callerEmail, not email(): who builds is told by the letters A to Z alone, as a draft's
  // testers are. Who develops is older than builders and compared without case; it stays so.
  private boolean builds(Space space) {
    return space.builds(callerEmail());
  }

  private boolean developsOrBuilds(Space space) {
    return develops(space) || builds(space);
  }

  private static String email() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.getPrincipal() instanceof Jwt jwt
        ? jwt.getClaimAsString("email")
        : null;
  }

  /**
   * The caller's e-mail as a space's builders and a built version name a person: the token's, its
   * letters {@code A} to {@code Z} lower-cased ({@link Emails#lower}). Null when the token carries
   * none, and a claim that is no string or is blank is none.
   */
  public String callerEmail() {
    Jwt jwt = token();
    return jwt != null && jwt.getClaims().get("email") instanceof String email && !email.isBlank()
        ? Emails.lower(email)
        : null;
  }

  /**
   * Who is acting, as a record names them: the token's e-mail as it sent it, else the username
   * ({@link Creator#actor}), what {@code credential_events} names its actor by. Null when nobody is
   * signed in.
   */
  public String actor() {
    Jwt jwt = token();
    return jwt == null ? null : Creator.actor(jwt.getClaims());
  }

  /**
   * Who is acting, as a row records its creator ({@link Creator#of}): what a controller reads from
   * the token it is handed, for a step whose service is given no token. Null when nobody is signed
   * in.
   */
  public Creator creator() {
    Jwt jwt = token();
    return jwt == null ? null : Creator.of(jwt.getClaims());
  }

  /**
   * The token's {@code sub}: whose an opening is, and whether an approver decides their own
   * request, are told by it, which a change of e-mail does not move. Null when nobody is signed in.
   */
  public String callerSubject() {
    Jwt jwt = token();
    return jwt == null ? null : jwt.getSubject();
  }

  /**
   * The token's {@code sub}, for a call on openings that names whose an opening is or tells an
   * approver from its requester: a request, a step, the caller's list or what waits for them, a
   * read within an opening.
   *
   * @throws AuthorizationDeniedException a token with no {@code sub}, or a blank one: nobody could
   *     be told its requester or its approver, so it is refused as a role it lacks is, 403 {@code
   *     forbidden} with the reason in the log, before anything is read or written
   */
  public String requiredSubject() {
    String subject = callerSubject();
    if (subject == null || subject.isBlank()) {
      throw new AuthorizationDeniedException(
          "the token carries no sub, by which an opening names its requester and its approver");
    }
    return subject;
  }

  private static Jwt token() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.getPrincipal() instanceof Jwt jwt ? jwt : null;
  }

  /** Who is acting, for a trail line: the token's email, else its login name, else its subject. */
  public static String caller() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth != null && auth.getPrincipal() instanceof Jwt jwt) {
      for (String claim : List.of("email", "preferred_username", "sub")) {
        String value = jwt.getClaimAsString(claim);
        if (value != null && !value.isBlank()) {
          return value;
        }
      }
    }
    return "system";
  }

  private static boolean has(String authority) {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null
        && auth.getAuthorities().stream()
            .map(GrantedAuthority::getAuthority)
            .anyMatch(authority::equals);
  }
}
