package com.reportix.aisolate.controller.render;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.reportix.aisolate.config.AuditText;
import com.reportix.aisolate.config.BedrockModels;
import java.io.IOException;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.core.io.ByteArrayResource;

/** The chart's settings.yaml binds as written: bracketed host keys keep their dots. */
class ControllerPropertiesTest {

  @Test
  void givenSettingsYaml_whenBound_thenHostKeysKeepTheirDotsAndProxyDomainsBind()
      throws IOException {
    // Arrange
    String yaml =
        """
        aisolate:
          controller:
            namespace: aisolate
            egress:
              hosts:
                "[acme-db.aisolate.svc]":
                  podSelector: {app: acme-db}
                  port: 5432
              proxy: {enabled: true, host: egress, port: 3128, domains: [models.example.com]}
            observability:
              otlpEndpoint: http://tempo.aisolate-monitoring.svc:4318
            resources:
              airlock: {"requests":{"cpu":"250m","ephemeral-storage":"256Mi"},"limits":{"cpu":"2"}}
              toolServer: {}
        """;
    StandardEnvironment environment = new StandardEnvironment();
    new YamlPropertySourceLoader()
        .load("settings.yaml", new ByteArrayResource(yaml.getBytes()))
        .forEach(source -> environment.getPropertySources().addFirst(source));

    // Act
    ControllerProperties settings =
        new Binder(ConfigurationPropertySources.get(environment))
            .bind("aisolate.controller", ControllerProperties.class)
            .get();

    // Assert
    assertThat(settings.egress().hosts()).containsOnlyKeys("acme-db.aisolate.svc");
    assertThat(settings.egress().hosts().get("acme-db.aisolate.svc"))
        .containsKey("podSelector")
        .containsKey("port");
    assertThat(settings.egress().proxies("models.example.com")).isTrue();
    assertThat(settings.egress().proxies("acme-db.aisolate.svc")).isFalse();
    assertThat(settings.otlpEndpoint()).isEqualTo("http://tempo.aisolate-monitoring.svc:4318");
    assertThat(settings.resources().airlock().requests())
        .containsEntry("cpu", "250m")
        .containsEntry("ephemeral-storage", "256Mi");
    assertThat(settings.resources().airlock().limits()).containsEntry("cpu", "2");
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "UNSET",
      value = {
        "http://keycloak.aisolate.svc:8080/realms/users/protocol/openid-connect/token",
        "UNSET"
      })
  void givenTheSettingsTokenUri_whenBound_thenIdentityHoldsIt(String tokenUri) throws IOException {
    // Arrange: the chart's platform.identity.tokenUri beside the issuer and the JWK set, or a
    // settings.yaml without it, as every chart before it wrote one
    String issuerUri = "https://keycloak.example.com/realms/users";
    String jwkSetUri =
        "http://keycloak.aisolate.svc:8080/realms/users/protocol/openid-connect/certs";
    String endpoints = "issuerUri: \"%s\", jwkSetUri: \"%s\"".formatted(issuerUri, jwkSetUri);
    String yaml =
        """
        aisolate:
          controller:
            identity: {%s}
        """
            .formatted(
                tokenUri == null ? endpoints : endpoints + ", tokenUri: \"" + tokenUri + "\"");

    // Act
    ControllerProperties settings = bind(yaml);

    // Assert: none without the key, so the connector reads the endpoint from the discovery document
    assertThat(settings.identity())
        .isEqualTo(new ControllerProperties.Identity(issuerUri, jwkSetUri, null, null, tokenUri));
  }

  @Test
  void givenAuditSettingsAndTheKeyInTheEnvironment_whenBound_thenTheIngestIsOn()
      throws IOException {
    // Arrange: the chart writes the URL into settings.yaml and the key, a Secret, into the env
    String yaml =
        """
        aisolate:
          controller:
            audit: {url: "http://backend.aisolate.svc:8085/v1/audit/events", failClosed: true, stdout: false}
        """;
    StandardEnvironment environment = new StandardEnvironment();
    new YamlPropertySourceLoader()
        .load("settings.yaml", new ByteArrayResource(yaml.getBytes()))
        .forEach(source -> environment.getPropertySources().addFirst(source));
    environment
        .getPropertySources()
        .replace(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                Map.of("AISOLATE_CONTROLLER_AUDIT_INGESTKEY", "the-key")));

    // Act
    ControllerProperties settings =
        new Binder(ConfigurationPropertySources.get(environment))
            .bind("aisolate.controller", ControllerProperties.class)
            .get();

    // Assert
    assertThat(settings.auditEnabled()).isTrue();
    assertThat(settings.audit().ingestKey()).isEqualTo("the-key");
    assertThat(settings.audit().stdout()).isFalse();
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "UNSET",
      value = {"UNSET, SEALED", "'', SEALED", "sealed, SEALED", "clear, CLEAR"})
  void givenTheModeOrNone_whenRead_thenThatModeAndSealedWhenNone(String written, AuditText mode)
      throws IOException {
    // Arrange: the chart's platform.audit.text, or a settings.yaml from before it
    String yaml =
        written == null
            ? """
            aisolate:
              controller:
                audit: {url: "http://backend.aisolate.svc:8085/v1/audit/events"}
            """
            : """
            aisolate:
              controller:
                audit: {url: "http://backend.aisolate.svc:8085/v1/audit/events", text: "%s"}
            """
                .formatted(written);

    // Act
    ControllerProperties settings = bind(yaml);

    // Assert: an absent setting never makes an install clear
    assertThat(settings.audit().text()).isEqualTo(mode);
  }

  @ParameterizedTest
  @ValueSource(strings = {"plain", "CLEAR", "Clear", " clear"})
  void givenAModeThatIsNone_whenRead_thenRefused(String written) {
    // Arrange: written, so a near miss is not read as either mode
    String yaml =
        """
        aisolate:
          controller:
            audit: {url: "http://backend.aisolate.svc:8085/v1/audit/events", text: "%s"}
        """
            .formatted(written);

    // Act
    Throwable thrown = catchThrowable(() -> bind(yaml));

    // Assert: the controller does not start, so it renders no pod a mode it would have guessed
    assertThat(thrown)
        .isInstanceOf(BindException.class)
        .rootCause()
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessage("AISOLATE_AUDIT_TEXT must be sealed or clear, not \"%s\"".formatted(written));
  }

  @ParameterizedTest
  @CsvSource({"settings.yaml, true", "environment, true", "neither, false"})
  void givenTheConversationsUrl_whenBound_thenItBindsFromSettingsYamlOrItsEnvironmentVariable(
      String where, boolean bound) throws IOException {
    // Arrange: the chart writes it into settings.yaml beside audit.url; the environment variable
    // binds as AISOLATE_CONTROLLER_AUDIT_INGESTKEY does
    String url = "http://backend.aisolate.svc:8085/v1/conversations";
    String yaml =
        where.equals("settings.yaml")
            ? """
            aisolate:
              controller:
                conversations: {url: "%s"}
            """
                .formatted(url)
            : """
            aisolate:
              controller:
                namespace: aisolate
            """;
    StandardEnvironment environment = new StandardEnvironment();
    new YamlPropertySourceLoader()
        .load("settings.yaml", new ByteArrayResource(yaml.getBytes()))
        .forEach(source -> environment.getPropertySources().addFirst(source));
    environment
        .getPropertySources()
        .replace(
            StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
            new SystemEnvironmentPropertySource(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                where.equals("environment")
                    ? Map.of("AISOLATE_CONTROLLER_CONVERSATIONS_URL", url)
                    : Map.of()));

    // Act
    ControllerProperties settings =
        new Binder(ConfigurationPropertySources.get(environment))
            .bind("aisolate.controller", ControllerProperties.class)
            .get();

    // Assert: neither, as a chart from before the setting renders: none
    assertThat(settings.conversations())
        .isEqualTo(bound ? new ControllerProperties.Conversations(url) : null);
  }

  @ParameterizedTest
  @CsvSource({"true", "false"})
  void givenSchedulingInSettingsYaml_whenBound_thenNodeSelectorAndTolerationsBindOrStayEmpty(
      boolean set) throws IOException {
    // Arrange: a tainted pool, or the chart's defaults ({} and [])
    String yaml =
        set
            ? """
            aisolate:
              controller:
                scheduling:
                  nodeSelector: {pool: robot}
                  tolerations:
                    - {key: pool, operator: Equal, value: robot, effect: NoSchedule}
                    - {key: pool, operator: Exists, effect: NoExecute, tolerationSeconds: 300}
            """
            : """
            aisolate:
              controller:
                scheduling: {nodeSelector: {}, tolerations: []}
            """;
    StandardEnvironment environment = new StandardEnvironment();
    new YamlPropertySourceLoader()
        .load("settings.yaml", new ByteArrayResource(yaml.getBytes()))
        .forEach(source -> environment.getPropertySources().addFirst(source));

    // Act
    ControllerProperties settings =
        new Binder(ConfigurationPropertySources.get(environment))
            .bind("aisolate.controller", ControllerProperties.class)
            .get();

    // Assert
    if (set) {
      assertThat(settings.scheduling().nodeSelector()).containsExactly(Map.entry("pool", "robot"));
      assertThat(settings.scheduling().tolerations())
          .containsExactly(
              new ControllerProperties.Toleration("pool", "Equal", "robot", "NoSchedule", null),
              new ControllerProperties.Toleration("pool", "Exists", null, "NoExecute", 300L));
    } else {
      assertThat(settings.scheduling().nodeSelector()).isEmpty();
      assertThat(settings.scheduling().tolerations()).isEmpty();
    }
  }

  @ParameterizedTest
  @CsvSource({"geography, GEOGRAPHY", "none, NONE", "any, ANY", ", ANY"})
  void givenSettingsYaml_whenBound_thenTheBedrockCrossRegionBindsAndDefaultsToAny(
      String written, BedrockModels.CrossRegion bound) throws IOException {
    // Arrange: the chart's platform.llms.bedrock.crossRegion, or a settings.yaml without it
    String yaml =
        written == null
            ? """
            aisolate:
              controller:
                namespace: aisolate
            """
            : """
            aisolate:
              controller:
                llms: {bedrock: {crossRegion: %s}}
            """
                .formatted(written);

    // Act
    ControllerProperties settings = bind(yaml);

    // Assert
    assertThat(settings.llms().bedrock().crossRegion()).isEqualTo(bound);
  }

  @ParameterizedTest
  @ValueSource(strings = {"eu", "global", "", " ", "GEOGRAPHY", "Geo-graphy"})
  void givenACrossRegionOtherThanTheThree_whenBound_thenTheBindingFails(String written) {
    // Arrange: written, so a blank value is not an absent one
    String yaml =
        """
        aisolate:
          controller:
            llms: {bedrock: {crossRegion: "%s"}}
        """
            .formatted(written);

    // Act
    Throwable thrown = catchThrowable(() -> bind(yaml));

    // Assert: the controller does not start on a setting it cannot read, nor on one read leniently
    assertThat(thrown)
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessage(
            "platform.llms.bedrock.crossRegion is any, geography or none, not \"%s\""
                .formatted(written));
  }

  @ParameterizedTest(name = "{0}")
  @CsvSource(
      delimiter = '|',
      value = {
        "absent, as a chart from before gateways writes it|''|1048576|1048576|268435456",
        "every value|gateway: {maxRequestBytes: 2048, maxAnswerBytes: 4096, auditBufferBytes: 1000}"
            + "|2048|4096|1000",
        "one value, the others absent|gateway: {maxAnswerBytes: 4096}|1048576|4096|268435456"
      })
  void givenGatewaySettings_whenBound_thenEachValueBindsOrTakesItsDefault(
      String written,
      String block,
      long maxRequestBytes,
      long maxAnswerBytes,
      long auditBufferBytes)
      throws IOException {
    // Arrange: the chart's platform.gateway, under the controller's settings
    String yaml =
        """
        aisolate:
          controller:
            namespace: aisolate
            %s
        """
            .formatted(block);

    // Act
    ControllerProperties settings = bind(yaml);

    // Assert: an install whose settings lack the block keeps working
    assertThat(settings.gateway())
        .isEqualTo(
            new ControllerProperties.Gateway(maxRequestBytes, maxAnswerBytes, auditBufferBytes));
  }

  /**
   * The buffer's emptyDir holds the buffer and, beyond it, what admitted calls still write once it
   * is full, failing closed: half the buffer, or eight of the largest lines the backend takes (four
   * calls, each its request and answer line), whichever is more.
   */
  @ParameterizedTest
  @CsvSource({
    // The defaults: half the buffer is the more, 384 MiB as before
    "1048576, 1048576, 268435456, 402653184",
    // The chart's floor for the buffer: eight lines of 1,463,660 bytes beyond it, not half of 1 MiB
    "1048576, 1048576, 1048576, 12757856",
    // The larger limit decides the line, the answer's as the request's: 8 × 5,657,964 beyond it
    "4194304, 1048576, 1048576, 46312288",
    "1048576, 4194304, 1048576, 46312288",
    // Small limits: a line is never below the backend's 1 MiB
    "2048, 4096, 1000, 8389608",
  })
  void givenAGatewaysLimits_whenItsBuffersVolumeIsSized_thenTheBufferAndRoomForAdmittedCallsBeyond(
      long maxRequestBytes, long maxAnswerBytes, long auditBufferBytes, long sizeLimit) {
    // Arrange
    ControllerProperties.Gateway gateway =
        new ControllerProperties.Gateway(maxRequestBytes, maxAnswerBytes, auditBufferBytes);

    // Act
    long sized = gateway.auditBufferSizeLimit();

    // Assert
    assertThat(sized).isEqualTo(sizeLimit);
  }

  @ParameterizedTest
  @CsvSource({
    "maxRequestBytes, 0",
    "maxAnswerBytes, -1",
    "auditBufferBytes, 0",
  })
  void givenAGatewayValueBelowOne_whenBound_thenTheBindingFailsNamingIt(String key, long value) {
    // Arrange
    String yaml =
        """
        aisolate:
          controller:
            gateway: {%s: %d}
        """
            .formatted(key, value);

    // Act
    Throwable thrown = catchThrowable(() -> bind(yaml));

    // Assert: the controller does not start on a limit no pod could keep
    assertThat(thrown)
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessage("platform.gateway.%s must be at least 1, not %d".formatted(key, value));
  }

  @ParameterizedTest
  @CsvSource({"12, 12", "1, 1", ", 30"})
  void givenSettingsYaml_whenBound_thenTheToolCallLimitBindsAndDefaultsToThirty(
      Integer written, int bound) throws IOException {
    // Arrange: the chart's platform.tools.callsPerMinute, or a settings.yaml from a chart that
    // predates it
    String yaml =
        written == null
            ? """
            aisolate:
              controller:
                namespace: aisolate
            """
            : """
            aisolate:
              controller:
                tools: {callsPerMinute: %d}
            """
                .formatted(written);

    // Act
    ControllerProperties settings = bind(yaml);

    // Assert
    assertThat(settings.tools().callsPerMinute()).isEqualTo(bound);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1})
  void givenAToolCallLimitBelowOne_whenBound_thenTheBindingFails(int written) {
    // Arrange
    String yaml =
        """
        aisolate:
          controller:
            tools: {callsPerMinute: %d}
        """
            .formatted(written);

    // Act
    Throwable thrown = catchThrowable(() -> bind(yaml));

    // Assert: the controller does not start rather than render pods that would refuse to start
    assertThat(thrown)
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessage("platform.tools.callsPerMinute is at least 1, not " + written);
  }

  @ParameterizedTest
  @CsvSource(
      value = {
        "'lending: {maxAirlocks: 3}', 3",
        "'lending: {maxAirlocks: 1}', 1",
        "'lending: {}', 8",
        "null, 8"
      },
      nullValues = "null")
  void givenSettingsYaml_whenBound_thenTheLendingLimitBindsAndDefaultsToEight(
      String lending, int bound) throws IOException {
    // Arrange: the chart's platform.lending.maxAirlocks, a block without it, or a settings.yaml
    // from a chart that predates it
    String yaml =
        """
        aisolate:
          controller:
            %s
        """
            .formatted(lending == null ? "namespace: aisolate" : lending);

    // Act
    ControllerProperties settings = bind(yaml);

    // Assert
    assertThat(settings.lending().maxAirlocks()).isEqualTo(bound);
  }

  @ParameterizedTest
  @ValueSource(ints = {0, -1})
  void givenALendingLimitBelowOne_whenBound_thenTheBindingFails(int written) {
    // Arrange
    String yaml =
        """
        aisolate:
          controller:
            lending: {maxAirlocks: %d}
        """
            .formatted(written);

    // Act
    Throwable thrown = catchThrowable(() -> bind(yaml));

    // Assert: the controller does not start rather than leave out every borrowed tool of every
    // version
    assertThat(thrown)
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessage("platform.lending.maxAirlocks is at least 1, not " + written);
  }

  @ParameterizedTest
  @CsvSource(
      value = {
        "'connectors: {maxAnswerBytes: 1024}', 1024",
        "'connectors: {}', 262144",
        "null, 262144"
      },
      nullValues = "null")
  void givenSettingsYaml_whenBound_thenTheConnectorsAnswerLimitBindsAndDefaultsTo256KiB(
      String connectors, long bound) throws IOException {
    // Arrange: the chart's platform.connectors.maxAnswerBytes, a block without it, or a
    // settings.yaml from a chart that predates connectors
    String yaml =
        """
        aisolate:
          controller:
            %s
        """
            .formatted(connectors == null ? "namespace: aisolate" : connectors);

    // Act
    ControllerProperties settings = bind(yaml);

    // Assert
    assertThat(settings.connectors().maxAnswerBytes()).isEqualTo(bound);
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1})
  void givenAConnectorsAnswerLimitBelowOne_whenBound_thenTheBindingFails(long written) {
    // Arrange
    String yaml =
        """
        aisolate:
          controller:
            connectors: {maxAnswerBytes: %d}
        """
            .formatted(written);

    // Act
    Throwable thrown = catchThrowable(() -> bind(yaml));

    // Assert: the controller does not start rather than render connectors that fail every call
    assertThat(thrown)
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessage("platform.connectors.maxAnswerBytes is at least 1, not " + written);
  }

  @Test
  void givenAToolCallLimitBelowTheReplicas_whenBound_thenTheBindingFailsNamingBoth() {
    // Arrange: 3 pods would each admit one call, 3 a minute together where the install says 2
    String yaml =
        """
        aisolate:
          controller:
            airlockPods: {replicas: 3}
            tools: {callsPerMinute: 2}
        """;

    // Act
    Throwable thrown = catchThrowable(() -> bind(yaml));

    // Assert
    assertThat(thrown)
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessage(
            "platform.tools.callsPerMinute is at least platform.airlock.replicas, 3, not 2");
  }

  @Test
  void givenAToolCallLimitEqualToTheReplicas_whenBound_thenBothAreTaken() throws IOException {
    // Arrange: one call a minute for each pod
    String yaml =
        """
        aisolate:
          controller:
            airlockPods: {replicas: 3}
            tools: {callsPerMinute: 3}
        """;

    // Act
    ControllerProperties settings = bind(yaml);

    // Assert
    assertThat(settings.tools().callsPerMinute()).isEqualTo(3);
    assertThat(settings.airlockPods().replicas()).isEqualTo(3);
  }

  @ParameterizedTest
  @CsvSource({"false, true", "true, false"})
  void givenATagOnlyImage_whenImagesBuilt_thenRefusedNamingItUnlessTagsAreAllowed(
      boolean allowTags, boolean refused) {
    // Arrange
    String pinned = "aisolate/x@sha256:" + "0".repeat(64);

    // Act
    Throwable thrown =
        catchThrowable(() ->
            new ControllerProperties.Images(
                pinned, "aisolate/tool-server:dev", pinned, pinned, "Never", allowTags));

    // Assert
    if (refused) {
      assertThat(thrown)
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessage(
              "the image aisolate/tool-server:dev has no digest: pin it as repository@sha256:..."
                  + " or set allowTags");
    } else {
      assertThat(thrown).isNull();
    }
  }

  @Test
  void givenSettingsYamlWithAnOpenCidr_whenBound_thenBindingFailsNamingTheHost()
      throws IOException {
    // Arrange
    String yaml =
        """
        aisolate:
          controller:
            egress:
              hosts:
                "[models.example.com]":
                  cidr: 0.0.0.0/0
                  port: 443
        """;
    StandardEnvironment environment = new StandardEnvironment();
    new YamlPropertySourceLoader()
        .load("settings.yaml", new ByteArrayResource(yaml.getBytes()))
        .forEach(source -> environment.getPropertySources().addFirst(source));

    // Act
    Throwable thrown =
        catchThrowable(() ->
            new Binder(ConfigurationPropertySources.get(environment))
                .bind("aisolate.controller", ControllerProperties.class)
                .get());

    // Assert: the controller does not start on a peer no policy would bound
    assertThat(thrown)
        .rootCause()
        .hasMessage(
            "egress.hosts[models.example.com]: the cidr 0.0.0.0/0 is too wide: /8 or longer");
  }

  private static ControllerProperties bind(String yaml) throws IOException {
    StandardEnvironment environment = new StandardEnvironment();
    new YamlPropertySourceLoader()
        .load("settings.yaml", new ByteArrayResource(yaml.getBytes()))
        .forEach(source -> environment.getPropertySources().addFirst(source));
    return new Binder(ConfigurationPropertySources.get(environment))
        .bind("aisolate.controller", ControllerProperties.class)
        .get();
  }
}
