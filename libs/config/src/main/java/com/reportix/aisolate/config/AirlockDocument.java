package com.reportix.aisolate.config;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * An airlock as the AIsolate UI defines it: the space it belongs to, its name, its description, who
 * may ask it, the LLMs and data sources its versions see beside the space's and the global ones,
 * whether it keeps conversations, the tools of one of its versions it lends to other airlocks, and
 * the outside tool servers its connectors take their tools from. What runs is its versions', which
 * name it; before the first deploy it has none.
 */
public record AirlockDocument(Metadata metadata, Spec spec) {

  /**
   * @param space the Space it belongs to
   * @param llms its own LLMs, beside its space's and the global ones
   * @param dataSources its own data sources, beside its space's and the global ones
   * @param conversations what it keeps of conversations; null, as every airlock written before the
   *     setting, keeps none and is written back without the key
   * @param lending the tools it lends to other airlocks; null, as every airlock written before the
   *     block, lends none and is written back without the key, so its revision stays as it was
   * @param toolServers the outside tool servers its connectors take their tools from, in the order
   *     written; null when absent, as every airlock written before the field, and then written back
   *     without the key: an empty list would be written, and give every airlock another revision
   */
  public record Spec(
      String space,
      String displayName,
      String description,
      Access access,
      List<Llm> llms,
      List<DataSource> dataSources,
      Conversations conversations,
      Lending lending,
      List<ToolServer> toolServers) {
    public Spec {
      llms = llms == null ? List.of() : List.copyOf(llms);
      dataSources = dataSources == null ? List.of() : List.copyOf(dataSources);
      toolServers = toolServers == null ? null : List.copyOf(toolServers);
    }

    /** An airlock that defines no tool server. */
    public Spec(
        String space,
        String displayName,
        String description,
        Access access,
        List<Llm> llms,
        List<DataSource> dataSources,
        Conversations conversations,
        Lending lending) {
      this(
          space, displayName, description, access, llms, dataSources, conversations, lending, null);
    }

    /** An airlock that lends nothing. */
    public Spec(
        String space,
        String displayName,
        String description,
        Access access,
        List<Llm> llms,
        List<DataSource> dataSources,
        Conversations conversations) {
      this(space, displayName, description, access, llms, dataSources, conversations, null, null);
    }

    /** An airlock that says nothing of conversations and lends nothing. */
    public Spec(
        String space,
        String displayName,
        String description,
        Access access,
        List<Llm> llms,
        List<DataSource> dataSources) {
      this(space, displayName, description, access, llms, dataSources, null, null, null);
    }

    /**
     * The same spec without its lending block, since a version's revision hashes its Airlock, a new
     * revision restarts its pods, and a lending must restart neither airlock. The tool servers
     * stay: what a version's pods are served of them is {@link AirlockDocument#servedTo}'s.
     */
    public Spec withoutLending() {
      return withoutLending(toolServers);
    }

    /** Without its lending block, and with {@code toolServers} in place of its own. */
    private Spec withoutLending(List<ToolServer> toolServers) {
      return new Spec(
          space,
          displayName,
          description,
          access,
          llms,
          dataSources,
          conversations,
          null,
          toolServers);
    }
  }

  /**
   * An outside MCP server whose tools a connector of this airlock offers, reached with a token
   * exchanged for the person's. The loader checks each entry alone ({@link
   * ConnectorRules#toolServerProblems}).
   *
   * @param id its name among the airlock's tool servers, which a connector's block names; under the
   *     rule of data source ids, since it ends up in names and lines as theirs do
   * @param url its address: https, or http for a service inside the cluster
   * @param audience the audience the server's tokens name, the one the exchange asks for
   * @param clientId the client of the exchange at the identity provider; null for AIsolate's own
   * @param secretRef the Secret that holds that client's secret: a document never holds the secret
   *     itself. The controller requires it for the tool server a connector names, as a data
   *     source's
   */
  public record ToolServer(
      String id, String url, String audience, String clientId, String secretRef) {}

  /** keep: null reads false. retentionDays: null for the install's. */
  public record Conversations(Boolean keep, Integer retentionDays) {}

  /**
   * The tools of one version of this airlock that other airlocks may call, each through its own
   * airlock pod. The loader checks the block alone: whether the version can lend, whether it has
   * the tools and whether each borrowing airlock is in the named space change without the block
   * changing, so the controller tells them.
   *
   * @param version the label of the version whose tools are lent; required once {@code to} holds an
   *     entry
   * @param to an entry per borrowing airlock, in the order written; none lends nothing
   */
  public record Lending(String version, List<Borrower> to) {
    public Lending {
      to = to == null ? List.of() : List.copyOf(to);
    }
  }

  /**
   * One borrowing airlock and what it is lent.
   *
   * @param space the borrowing airlock's space: an airlock id can be freed and taken by another
   *     team, so the space ties the lending to the team it was meant for
   * @param airlock the borrowing airlock's id, never this airlock's
   * @param tools the tools lent to it, by the names the lending version lists, at least one; no
   *     wildcard, and no borrowed tool, which would lend it onward
   */
  public record Borrower(String space, String airlock, List<String> tools) {
    public Borrower {
      tools = tools == null ? List.of() : List.copyOf(tools);
    }
  }

  /**
   * Who may ask every version of the airlock besides holders of its space's roles: holders of its
   * own roles (the token's roles claim, exact; {@code *} is no wildcard, none at all allowed),
   * through the OAuth clients that may call by {@code azp}, {@code *} for any, and the machine
   * clients admitted by {@code azp} alone on a token without an e-mail, exact and none by default.
   * The tool callers are the OAuth clients that may call its versions' tools directly, without a
   * question, by {@code azp}, exact and none by default.
   *
   * <p>{@code clients} and {@code toolCallers} are left out of a document when empty, so an airlock
   * written without them renders, and hashes to a revision, as it did before them: no running
   * version restarts for a field it does not use.
   */
  public record Access(
      List<String> roles,
      List<String> callers,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> clients,
      @JsonInclude(JsonInclude.Include.NON_EMPTY) List<String> toolCallers) {
    public Access {
      roles = roles == null ? List.of() : List.copyOf(roles);
      callers = callers == null ? List.of() : List.copyOf(callers);
      clients = clients == null ? List.of() : List.copyOf(clients);
      toolCallers = toolCallers == null ? List.of() : List.copyOf(toolCallers);
    }

    public Access(List<String> roles, List<String> callers, List<String> clients) {
      this(roles, callers, clients, List.of());
    }

    public Access(List<String> roles, List<String> callers) {
      this(roles, callers, List.of(), List.of());
    }
  }

  public String name() {
    return metadata.name();
  }

  public String displayName() {
    return spec.displayName() == null || spec.displayName().isBlank() ? name() : spec.displayName();
  }

  /** False unless the document says spec.conversations.keep: true. */
  public boolean keepsConversations() {
    return spec.conversations() != null && Boolean.TRUE.equals(spec.conversations().keep());
  }

  /** The block is there and lends to at least one airlock. */
  public boolean lends() {
    return spec != null && spec.lending() != null && !spec.lending().to().isEmpty();
  }

  /** Its tool servers in the order written; none when it defines none. */
  public List<ToolServer> toolServers() {
    return spec == null || spec.toolServers() == null ? List.of() : spec.toolServers();
  }

  /** Its tool server of that id, or null. */
  public ToolServer toolServer(String id) {
    return toolServers().stream()
        .filter(toolServer -> id != null && id.equals(toolServer.id()))
        .findFirst()
        .orElse(null);
  }

  /** The same document without its lending block ({@link Spec#withoutLending}). */
  public AirlockDocument withoutLending() {
    return spec == null ? this : new AirlockDocument(metadata, spec.withoutLending());
  }

  /**
   * The document {@code version}'s pods are served: without its lending block, and with the one
   * tool server a connector's block names, or no {@code toolServers} key for any other version. A
   * version's revision hashes its Airlock and a new revision restarts its pods, so a tool server
   * added or changed restarts the connector naming it and no other version; a chat version never
   * learns a tool server's address; and the connector's own loader still finds the server its block
   * names.
   */
  public AirlockDocument servedTo(AirlockVersionDocument version) {
    if (spec == null) {
      return this;
    }
    ToolServer named =
        version.isConnector() ? toolServer(version.spec().connector().toolServer()) : null;
    return new AirlockDocument(
        metadata, spec.withoutLending(named == null ? null : List.of(named)));
  }
}
