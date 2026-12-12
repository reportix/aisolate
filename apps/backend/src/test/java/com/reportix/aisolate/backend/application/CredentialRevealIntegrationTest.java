package com.reportix.aisolate.backend.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.credential.CredentialRepository;
import com.reportix.aisolate.backend.infrastructure.crypto.CredentialCipher;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.time.Instant;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.json.JsonMapper;

/**
 * The reveal through the whole stack with an injected principal: the 200 and stale-login paths, for
 * a data source's login, a model's keys and a tool server's client secret.
 */
@SpringBootTest(classes = BackendApplication.class)
@AutoConfigureMockMvc
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_reveal")
class CredentialRevealIntegrationTest {

  private static final String REF = "aisolate-ds-reveal-abc123";

  /** The Secret of the tool server archive of reveal-lab/reveal-archive. */
  private static final String TS_REF = "reveal-lab-reveal-archive-ts-archive-abc123";

  /** archive's client secret, as it was typed in the airlock's form. */
  private static final String CLIENT_SECRET = "ts-r3veal-Q7x";

  private static final JsonMapper JSON = JsonMapper.builder().build();

  @Autowired MockMvc mvc;
  @Autowired JdbcClient db;
  @Autowired CredentialCipher cipher;
  @Autowired CredentialRepository rows;

  @BeforeEach
  void seed() {
    db.sql(
            "INSERT INTO data_sources (id, url, secret_ref, created_by, created_by_name)"
                + " VALUES ('reveal', 'jdbc:postgresql://x/y', ?, 'andrew', 'Andrew')"
                + " ON CONFLICT (id) DO NOTHING")
        .param(REF)
        .update();
    if (rows.find(REF).isEmpty()) {
      CredentialCipher.Sealed sealed =
          cipher.seal(
              REF,
              JSON.writeValueAsBytes(
                  new TreeMap<>(Map.of("password", "hunter2", "username", "reader"))));
      rows.insert(
          new CredentialRepository.Row(
              REF,
              "install",
              "",
              "ds",
              "reveal",
              cipher.keyId(),
              sealed.nonce(),
              sealed.ciphertext(),
              "andrew"));
    }
  }

  private static RequestPostProcessor caller(long authTime, String... authorities) {
    return caller("aisolate-ui", authTime, authorities);
  }

  private static RequestPostProcessor caller(String azp, long authTime, String... authorities) {
    return jwt()
        .jwt(j ->
            j.claim("email", "andrew@example.com").claim("azp", azp).claim("auth_time", authTime))
        .authorities(
            java.util.Arrays.stream(authorities)
                .<org.springframework.security.core.GrantedAuthority>map(
                    SimpleGrantedAuthority::new)
                .toList());
  }

  @Test
  void givenAnAdminWhoSignedInJustNow_whenRevealed_then200WithTheValuesAndNoStore()
      throws Exception {
    // Arrange
    RequestPostProcessor admin = caller(Instant.now().getEpochSecond(), "ROLE_AISOLATE_ADMIN");

    // Act
    var result = mvc.perform(post("/v1/credentials/{ref}/reveal", REF).with(admin));

    // Assert
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.values.username").value("reader"))
        .andExpect(jsonPath("$.values.password").value("hunter2"))
        .andExpect(header().string("Cache-Control", "no-store"));
    CredentialRepository.Event last = rows.events(REF).getLast();
    assertThat(last.action()).isEqualTo("revealed");
    assertThat(last.actor()).isEqualTo("andrew@example.com");
  }

  @Test
  void givenABedrockModelsRow_whenRevealed_thenBothKeys() throws Exception {
    // Arrange: an install's Bedrock model, its two keys sealed in one row as a save seals them
    String ref = "aisolate-llm-claude-abc123";
    db.sql(
            "INSERT INTO llms (id, provider, url, model, secret_ref, created_by, created_by_name)"
                + " VALUES ('claude', 'bedrock',"
                + " 'https://bedrock-runtime.eu-central-1.amazonaws.com',"
                + " 'eu.anthropic.claude-haiku-4-5-20251001-v1:0', ?, 'andrew', 'Andrew') ON"
                + " CONFLICT (id) DO NOTHING")
        .param(ref)
        .update();
    if (rows.find(ref).isEmpty()) {
      CredentialCipher.Sealed sealed =
          cipher.seal(
              ref,
              JSON.writeValueAsBytes(
                  new TreeMap<>(
                      Map.of("accessKeyId", "AKIDREVEAL83", "secretAccessKey", "aws-s3cret-84"))));
      rows.insert(
          new CredentialRepository.Row(
              ref,
              "install",
              "",
              "llm",
              "claude",
              cipher.keyId(),
              sealed.nonce(),
              sealed.ciphertext(),
              "andrew"));
    }
    RequestPostProcessor admin = caller(Instant.now().getEpochSecond(), "ROLE_AISOLATE_ADMIN");

    // Act
    var result = mvc.perform(post("/v1/credentials/{ref}/reveal", ref).with(admin));

    // Assert
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.values.accessKeyId").value("AKIDREVEAL83"))
        .andExpect(jsonPath("$.values.secretAccessKey").value("aws-s3cret-84"))
        .andExpect(jsonPath("$.values.length()").value(2))
        .andExpect(header().string("Cache-Control", "no-store"));
    assertThat(rows.events(ref).getLast().action()).isEqualTo("revealed");
  }

  @Test
  void givenAnAdminWhoseLoginIsStale_whenRevealed_then403StaleLoginWithTheReason()
      throws Exception {
    // Arrange
    RequestPostProcessor admin =
        caller(Instant.now().minusSeconds(301).getEpochSecond(), "ROLE_AISOLATE_ADMIN");

    // Act
    var result = mvc.perform(post("/v1/credentials/{ref}/reveal", REF).with(admin));

    // Assert
    String body =
        result
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.detail").value("sign in again to reveal"))
            .andExpect(jsonPath("$.reason").value("stale_login"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(body.contains("hunter2")).as("the password in the answer").isFalse();
    CredentialRepository.Event last = rows.events(REF).getLast();
    assertThat(last.action()).isEqualTo("reveal_refused");
    assertThat(last.reason()).isEqualTo("stale_login");
  }

  @Test
  void givenTheCliClient_whenRevealed_then403WrongClient() throws Exception {
    // Arrange
    RequestPostProcessor admin =
        caller("aisolate-cli", Instant.now().getEpochSecond(), "ROLE_AISOLATE_ADMIN");

    // Act
    var result = mvc.perform(post("/v1/credentials/{ref}/reveal", REF).with(admin));

    // Assert
    String body =
        result
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.reason").value("wrong_client"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(body.contains("hunter2")).as("the password in the answer").isFalse();
    assertThat(rows.events(REF).getLast().reason()).isEqualTo("wrong_client");
  }

  @ParameterizedTest
  @ValueSource(strings = {"x' OR 1=1", "a b"})
  void givenAnOddRef_whenRevealed_then404(String ref) throws Exception {
    // Arrange
    RequestPostProcessor admin = caller(Instant.now().getEpochSecond(), "ROLE_AISOLATE_ADMIN");

    // Act: the template variable is URL-encoded on expansion
    var result = mvc.perform(post("/v1/credentials/{ref}/reveal", ref).with(admin));

    // Assert
    result.andExpect(status().isNotFound());
  }

  @Test
  void givenADeveloper_whenRevealed_then403AndNothingRecorded() throws Exception {
    // Arrange
    int before = rows.events(REF).size();
    RequestPostProcessor developer = caller(Instant.now().getEpochSecond());

    // Act
    var result = mvc.perform(post("/v1/credentials/{ref}/reveal", REF).with(developer));

    // Assert
    result.andExpect(status().isForbidden());
    assertThat(rows.events(REF)).hasSize(before);
  }

  /** reveal-archive and its tool server archive, its client secret sealed as a save seals it. */
  private void seedToolServer() {
    db.sql(
            "INSERT INTO spaces (id, name) VALUES ('reveal-lab', 'Reveal lab') ON CONFLICT (id) DO"
                + " NOTHING")
        .update();
    db.sql(
            "INSERT INTO airlocks (id, space_id, name, definition) VALUES ('reveal-archive',"
                + " 'reveal-lab', 'Archive', ?::jsonb) ON CONFLICT (id) DO NOTHING")
        .param(
            "{\"callers\":[\"*\"],\"tool_servers\":[{\"id\":\"archive\","
                + "\"url\":\"https://archive.internal.example/mcp\",\"audience\":\"archive-api\","
                + "\"client_id\":null,\"secret_ref\":\""
                + TS_REF
                + "\"}]}")
        .update();
    if (rows.find(TS_REF).isEmpty()) {
      CredentialCipher.Sealed sealed =
          cipher.seal(
              TS_REF, JSON.writeValueAsBytes(new TreeMap<>(Map.of("clientSecret", CLIENT_SECRET))));
      rows.insert(
          new CredentialRepository.Row(
              TS_REF,
              "airlock",
              "reveal-lab/reveal-archive",
              "ts",
              "archive",
              cipher.keyId(),
              sealed.nonce(),
              sealed.ciphertext(),
              "jasmine@example.com"));
    }
  }

  @Test
  void givenAToolServersSecret_whenTheAdminReveals_thenClientSecretAndARevealedEvent()
      throws Exception {
    // Arrange
    seedToolServer();
    RequestPostProcessor admin = caller(Instant.now().getEpochSecond(), "ROLE_AISOLATE_ADMIN");

    // Act
    var result = mvc.perform(post("/v1/credentials/{ref}/reveal", TS_REF).with(admin));

    // Assert: read back as any credential, under the key its Secret holds it by
    result
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.values.clientSecret").value(CLIENT_SECRET))
        .andExpect(jsonPath("$.values.length()").value(1))
        .andExpect(header().string("Cache-Control", "no-store"));
    CredentialRepository.Event last = rows.events(TS_REF).getLast();
    assertThat(last.action()).isEqualTo("revealed");
    assertThat(last.actor()).isEqualTo("andrew@example.com");
    assertThat(last.kind()).isEqualTo("ts");
    assertThat(last.ownerKind()).isEqualTo("airlock");
    assertThat(last.itemId()).isEqualTo("archive");
  }

  @Test
  void givenAToolServersSecret_whenADeveloperReveals_then403AndNothingRevealed() throws Exception {
    // Arrange: the developer who typed it may not read it back
    seedToolServer();
    int before = rows.events(TS_REF).size();
    RequestPostProcessor developer = caller(Instant.now().getEpochSecond());

    // Act
    var result = mvc.perform(post("/v1/credentials/{ref}/reveal", TS_REF).with(developer));

    // Assert
    String body =
        result.andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();
    assertThat(body.contains(CLIENT_SECRET)).as("the client secret in the answer").isFalse();
    assertThat(rows.events(TS_REF)).hasSize(before);
  }

  @Test
  void givenAToolServersSecretAndAStaleLogin_whenRevealed_then403AndAReasonedRefusal()
      throws Exception {
    // Arrange
    seedToolServer();
    RequestPostProcessor admin =
        caller(Instant.now().minusSeconds(301).getEpochSecond(), "ROLE_AISOLATE_ADMIN");

    // Act
    var result = mvc.perform(post("/v1/credentials/{ref}/reveal", TS_REF).with(admin));

    // Assert
    String body =
        result
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.reason").value("stale_login"))
            .andReturn()
            .getResponse()
            .getContentAsString();
    assertThat(body.contains(CLIENT_SECRET)).as("the client secret in the answer").isFalse();
    CredentialRepository.Event last = rows.events(TS_REF).getLast();
    assertThat(last.action()).isEqualTo("reveal_refused");
    assertThat(last.reason()).isEqualTo("stale_login");
  }
}
