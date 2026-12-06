package com.reportix.aisolate.backend;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.assignableTo;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.methods;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noMethods;

import com.reportix.aisolate.backend.application.AuditIngestController;
import com.reportix.aisolate.backend.application.AuditKeyController;
import com.reportix.aisolate.backend.application.BuildController;
import com.reportix.aisolate.backend.application.CodeController;
import com.reportix.aisolate.backend.application.ConversationIngestController;
import com.reportix.aisolate.backend.infrastructure.security.Access;
import com.reportix.aisolate.backend.infrastructure.security.UserTokens;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.conditions.ArchConditions;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RequestMapping;

/** Rules of the backend (docs/security.md) that must hold in code, not only in prose. */
@AnalyzeClasses(
    packages = "com.reportix.aisolate",
    importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenNoKeycloakImport =
      noClasses().should().dependOnClassesThat().resideInAPackage("org.keycloak..");

  /** The control plane never talks to a model or a tool server: that is the airlock pod's job. */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenNoModelOrToolClient =
      noClasses()
          .should()
          .dependOnClassesThat()
          .resideInAnyPackage("org.springframework.ai..", "io.modelcontextprotocol..");

  /**
   * KMS is reached through the key service alone: its client carries the timeouts an airlock pod's
   * wait for a key needs, and its refusals carry neither a key nor AWS's whole answer. A second
   * caller of the AWS SDK would bring neither.
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenOnlyTheKeyServiceUsesTheAwsSdk =
      noClasses()
          .that()
          .resideOutsideOfPackage("..infrastructure.keys..")
          .should()
          .dependOnClassesThat()
          .resideInAPackage("software.amazon.awssdk..");

  /** No chat code in the backend: the exchange, the agent loop and the handlers live in the pod. */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenNoChatClass =
      noClasses().that().resideInAPackage("..backend..").should().haveSimpleNameContaining("Chat");

  /**
   * Controllers get the Jwt injected; nothing outside infrastructure reads the security context.
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenOnlyInfrastructureReadsTheSecurityContext =
      noClasses()
          .that()
          .resideOutsideOfPackage("..backend.infrastructure..")
          .should()
          .accessClassesThat()
          .belongToAnyOf(SecurityContextHolder.class);

  /**
   * Spring Boot builds the API's decoder, for the operators' tokens, only while no {@link
   * JwtDecoder} bean exists: a second one, the users' identity provider's say, would take its place
   * and let a person's token into the API. {@link UserTokens} keeps the users' decoder as a field.
   * The libraries the backend imports are held to it too: their beans are the backend's.
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenNoJwtDecoderBeanIsDeclared =
      noMethods()
          .that()
          .areAnnotatedWith(Bean.class)
          .should()
          .haveRawReturnType(assignableTo(JwtDecoder.class));

  /**
   * A decoder made a bean by its class takes the API's place as a {@code @Bean} method's would:
   * {@code @Component} and every annotation it marks, {@code @Configuration} and {@code @Service}
   * among them.
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenNoJwtDecoderIsAComponent =
      noClasses()
          .that()
          .areMetaAnnotatedWith(Component.class)
          .should()
          .beAssignableTo(JwtDecoder.class);

  /**
   * The SDK is what a developer's jar compiles against: nothing but the JDK may leak into it, its
   * {@code javax.sql} included (a handler's data source).
   */
  @ArchTest
  static final ArchRule givenCodebase_whenAnalyzed_thenSdkDependsOnTheJdkOnly =
      classes()
          .that()
          .resideInAPackage("com.reportix.aisolate.sdk..")
          .should()
          .onlyDependOnClassesThat(
              resideInAnyPackage("java..", "javax.sql..", "com.reportix.aisolate.sdk..")
                  .or(
                      DescribedPredicate.describe(
                          "a primitive or an array", c -> c.isPrimitive() || c.isArray())));

  /**
   * The filter chain only authenticates; each endpoint names who may call it, one of {@link
   * Access}'s expressions: the admin, a developer of the space, a developer of any space, the
   * audit's readers, those who build in the space, the readers of its versions' record, the readers
   * of an airlock's lending, who may request an opening, the approver, the readers of openings,
   * those and a requester for their own, or anyone signed in for a list filtered to what they may
   * see. The audit ingest, a person's audit key, the code fetch, a conversation's open and append
   * and a person's history are no user's ({@link
   * #givenPodEndpoints_whenAnalyzed_thenTheyAreTheOnlyEndpointsWithoutARole}).
   */
  @ArchTest
  static final ArchRule givenControllers_whenAnalyzed_thenEveryEndpointNamesItsUiRoles =
      methods()
          .that()
          .areMetaAnnotatedWith(RequestMapping.class)
          .and()
          .areDeclaredInClassesThat()
          .resideInAPackage("..backend..")
          .and()
          .areNotDeclaredIn(AuditIngestController.class)
          .and()
          .areNotDeclaredIn(AuditKeyController.class)
          .and()
          .areNotDeclaredIn(CodeController.class)
          .and()
          .areNotDeclaredIn(ConversationIngestController.class)
          .should()
          .beAnnotatedWith(
              DescribedPredicate.describe(
                  "@PreAuthorize with one of Access's expressions",
                  a ->
                      a.getRawType().isEquivalentTo(PreAuthorize.class)
                          && List.of(
                                  Access.ADMIN,
                                  Access.DEVELOPER,
                                  Access.DEVELOPER_ANYWHERE,
                                  Access.AUDIT_READER,
                                  Access.BUILDER,
                                  Access.RECORD_READER,
                                  Access.LENDING_READER,
                                  Access.OPENING_REQUESTER,
                                  Access.APPROVER,
                                  Access.OPENINGS_READER,
                                  Access.OWN_OPENINGS_READER,
                                  Access.SIGNED_IN)
                              .contains(a.get("value").orElse(null))));

  /**
   * The two checks that admit a builder, who is no developer, are named by the building endpoints
   * alone, and those live in {@link BuildController}: an endpoint anywhere else that took one of
   * them would open to people the space never let past its building pages.
   */
  @ArchTest
  static final ArchRule
      givenControllers_whenAnalyzed_thenOnlyTheBuildControllerNamesTheBuildersChecks =
          methods()
              .that()
              .areMetaAnnotatedWith(RequestMapping.class)
              .and()
              .areDeclaredInClassesThat()
              .resideInAPackage("..backend..")
              .and()
              .areNotDeclaredIn(BuildController.class)
              .should()
              .notBeAnnotatedWith(
                  DescribedPredicate.describe(
                      "@PreAuthorize with a check that admits a builder",
                      a ->
                          a.getRawType().isEquivalentTo(PreAuthorize.class)
                              && List.of(Access.BUILDER, Access.RECORD_READER)
                                  .contains(a.get("value").orElse(null))));

  /**
   * An airlock pod hands its audit lines over and asks for a person's audit key with its airlock's
   * ingest token, and both pods fetch its code with its code token, not a user's; an airlock pod
   * opens a person's conversation with its ingest token and the person's token, appends to it with
   * its ingest token and the ticket the open gave, and lists, reads and deletes the person's
   * conversations with its ingest token and the person's token. The only endpoints without a role,
   * each by its class and its name, so a second endpoint in those classes cannot slip past the rule
   * above. AuditIntegrationTest, AuditKeyIntegrationTest, CodeIntegrationTest,
   * ConversationIngestIntegrationTest and ConversationHistoryIntegrationTest pin what they check
   * instead.
   */
  @ArchTest
  static final ArchRule givenPodEndpoints_whenAnalyzed_thenTheyAreTheOnlyEndpointsWithoutARole =
      methods()
          .that()
          .areMetaAnnotatedWith(RequestMapping.class)
          .and()
          .areDeclaredInClassesThat()
          .belongToAnyOf(
              AuditIngestController.class,
              AuditKeyController.class,
              CodeController.class,
              ConversationIngestController.class)
          .should(
              ArchConditions.have(
                  DescribedPredicate.<JavaMethod>describe(
                      "a name its class allows: ingest, keyFor, fetch, or a conversation's",
                      m ->
                          Map.of(
                                  AuditIngestController.class.getName(), List.of("ingest"),
                                  AuditKeyController.class.getName(), List.of("keyFor"),
                                  CodeController.class.getName(), List.of("fetch"),
                                  ConversationIngestController.class.getName(),
                                      List.of(
                                          "open", "append", "list", "read", "delete", "deleteAll"))
                              .getOrDefault(m.getOwner().getName(), List.of())
                              .contains(m.getName()))))
          .andShould()
          .notBeAnnotatedWith(PreAuthorize.class);
}
