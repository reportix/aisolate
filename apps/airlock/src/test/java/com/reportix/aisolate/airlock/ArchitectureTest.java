package com.reportix.aisolate.airlock;

import static com.tngtech.archunit.core.domain.JavaCall.Predicates.target;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.properties.HasName.Predicates.name;
import static com.tngtech.archunit.core.domain.properties.HasOwner.Predicates.With.owner;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.AbstractOAuth2Token;

/** Rules of the airlock pod (docs/security.md) that must hold in code. */
@AnalyzeClasses(
    packages = "com.reportix.aisolate",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenNoKeycloakImport =
      noClasses().should().dependOnClassesThat().resideInAPackage("org.keycloak..");

  /**
   * The pod keeps no database of its own; the data sources it opens are the airlock's, handed to
   * the handlers through the SDK.
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenNoDatabase =
      noClasses()
          .that()
          .resideInAPackage("..airlock..")
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("org.springframework.jdbc..", "org.flywaydb..");

  /**
   * Keeps the chat package away from the MCP client, the one class that reads the user's token from
   * the request's security context.
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenChatPackageDoesNotDependOnInfrastructure =
      noClasses()
          .that()
          .resideInAPackage("..airlock.domain.chat..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..airlock.infrastructure..");

  @ArchTest
  static final ArchRule
      givenCodebase_whenAnalyzed_thenChatPackageDoesNotDependOnIdentityOrSecurity =
          noClasses()
              .that()
              .resideInAPackage("..airlock.domain.chat..")
              .should()
              .dependOnClassesThat()
              .resideInAnyPackage(
                  "org.springframework.security..", "com.reportix.aisolate.identity..");

  /**
   * The exchange of a request in OpenAI's format keeps the chat package's rules: it runs the agent
   * loop the chat package runs, so it stays as far from the MCP client, which reads the person's
   * token.
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenOpenAiPackageDoesNotDependOnInfrastructure =
      noClasses()
          .that()
          .resideInAPackage("..airlock.domain.openai..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("..airlock.infrastructure..");

  /**
   * Nor does it see Spring Security's types or the identity library, the token among them: the
   * controller hands it the asking client's id and the exchange's manager, never the token.
   */
  @ArchTest
  static final ArchRule
      givenCodebase_whenAnalyzed_thenOpenAiPackageDoesNotDependOnIdentityOrSecurity =
          noClasses()
              .that()
              .resideInAPackage("..airlock.domain.openai..")
              .should()
              .dependOnClassesThat()
              .resideInAnyPackage(
                  "org.springframework.security..", "com.reportix.aisolate.identity..");

  /**
   * A gateway's service and its routes to the models never see Spring Security's types, the token
   * among them, so the caller's token cannot reach a model's server: admission, which reads the
   * token, hands them who asks, never the token itself.
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenTheCallersTokenCannotReachAModelRoute =
      noClasses()
          .that()
          .resideInAnyPackage("..airlock.domain.gateway..", "..airlock.infrastructure.gateway..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("org.springframework.security..");

  /**
   * The MCP SDK's server is the door's alone: built and answered behind its transport, so the
   * door's controller keeps its own order of checks and nothing else serves MCP.
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenOnlyTheDoorUsesTheMcpSdksServer =
      noClasses()
          .that()
          .resideOutsideOfPackage("..airlock.infrastructure.door..")
          .and()
          .resideInAPackage("..airlock..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("io.modelcontextprotocol.server..");

  /** The security context is read in exactly one package; controllers get the Jwt injected. */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenOnlyInfrastructureReadsTheSecurityContext =
      noClasses()
          .that()
          .resideOutsideOfPackage("..airlock.infrastructure..")
          .and()
          .resideInAPackage("..airlock..")
          .should()
          .accessClassesThat()
          .belongToAnyOf(SecurityContextHolder.class);

  /**
   * The person's raw token is read in exactly four classes: the MCP client, which forwards it to
   * the tool server, the conversation client, which hands it to the backend's open, the client of
   * the lending entries, which sends it to the lending pod's address alone, and a connector's
   * entry, which hands it to the exchange, whose identity provider alone receives it.
   */
  @ArchTest
  static final ArchRule
      givenCodebase_whenAnalyzed_thenOnlyTheMcpTheConversationAndTheLendingClientsAndAConnectorReadTheTokenValue =
          noClasses()
              .that()
              .doNotHaveFullyQualifiedName(
                  "com.reportix.aisolate.airlock.infrastructure.mcp.McpSyncToolClient")
              .and()
              .doNotHaveFullyQualifiedName(
                  "com.reportix.aisolate.airlock.infrastructure.conversation.BackendConversations")
              .and()
              .doNotHaveFullyQualifiedName(
                  "com.reportix.aisolate.airlock.infrastructure.lending.HttpLenders")
              .and()
              .doNotHaveFullyQualifiedName(
                  "com.reportix.aisolate.airlock.domain.connector.ConnectorEntry")
              .should()
              .callMethodWhere(
                  target(name("getTokenValue"))
                      .and(target(owner(assignableTo(AbstractOAuth2Token.class)))));
}
