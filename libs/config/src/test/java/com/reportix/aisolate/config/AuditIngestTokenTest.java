package com.reportix.aisolate.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

class AuditIngestTokenTest {

  private static final String KEY = "test-ingest-key";
  private static final String SPACE = "hr-acme";
  private static final String AIRLOCK = "acme-hr";
  private static final String VERSION = "v1";

  @Test
  void givenAVersionsTokens_whenMatchedAgainstThatVersion_thenEachMatchesAsWhatItIsAlone() {
    // Arrange
    String ingest = AuditIngestToken.of(KEY, SPACE, AIRLOCK, VERSION);
    String code = AuditIngestToken.ofCode(KEY, SPACE, AIRLOCK, VERSION);

    // Act
    boolean ingestAsIngest = AuditIngestToken.matches(KEY, ingest, SPACE, AIRLOCK, VERSION);
    boolean codeAsCode = AuditIngestToken.matchesCode(KEY, code, SPACE, AIRLOCK, VERSION);
    boolean codeAsIngest = AuditIngestToken.matches(KEY, code, SPACE, AIRLOCK, VERSION);
    boolean ingestAsCode = AuditIngestToken.matchesCode(KEY, ingest, SPACE, AIRLOCK, VERSION);

    // Assert
    assertThat(ingestAsIngest).isTrue();
    assertThat(codeAsCode).isTrue();
    assertThat(codeAsIngest).isFalse();
    assertThat(ingestAsCode).isFalse();
  }

  @ParameterizedTest
  @CsvSource({
    "hr-acme, acme-hr, v2",
    "hr-acme, acme-payroll, v1",
    "sales-acme, acme-hr, v1",
    // the version's own names, in another order
    "acme-hr, hr-acme, v1",
    "hr-acme, v1, acme-hr"
  })
  void givenAVersionsTokens_whenMatchedAgainstAnotherVersion_thenNeitherMatches(
      String space, String airlock, String version) {
    // Arrange
    String ingest = AuditIngestToken.of(KEY, SPACE, AIRLOCK, VERSION);
    String code = AuditIngestToken.ofCode(KEY, SPACE, AIRLOCK, VERSION);

    // Act
    boolean asIngest = AuditIngestToken.matches(KEY, ingest, space, airlock, version);
    boolean asCode = AuditIngestToken.matchesCode(KEY, code, space, airlock, version);

    // Assert
    assertThat(asIngest).isFalse();
    assertThat(asCode).isFalse();
  }

  @ParameterizedTest
  @CsvSource({
    "code, hr-acme/acme-hr, v1",
    "code/hr-acme, acme-hr, v1",
    "code, hr-acme, acme-hr/v1"
  })
  void givenAVersionsCodeToken_whenMatchedAsTheIngestTokenOfNamesThatSpellWhatItSigns_thenNoMatch(
      String space, String airlock, String version) {
    // Arrange: the code token signs code/<space>/<airlock>/<version>, and these three names joined
    // by slashes are that text as well
    String code = AuditIngestToken.ofCode(KEY, SPACE, AIRLOCK, VERSION);

    // Act
    boolean asIngest = AuditIngestToken.matches(KEY, code, space, airlock, version);

    // Assert: a code token admits no audit line and no person's key, under any names
    assertThat(asIngest).isFalse();
  }

  @ParameterizedTest
  @CsvSource({"acme-hr, v1, ''", "'', acme-hr, v1", "acme-hr, '', v1", "acme-hr/v1, '', ''"})
  void givenTheIngestTokenOfASpaceNamedCode_whenMatchedAsACodeToken_thenNoMatch(
      String space, String airlock, String version) {
    // Arrange: the ingest token whose text begins as a code token's does, code/acme-hr/v1. A code
    // token's text has one name more, so no three names spell it: these come nearest
    String ingest = AuditIngestToken.of(KEY, "code", AIRLOCK, VERSION);

    // Act
    boolean asCode = AuditIngestToken.matchesCode(KEY, ingest, space, airlock, version);

    // Assert: an ingest token fetches no code
    assertThat(asCode).isFalse();
  }

  @ParameterizedTest
  @CsvSource({"hr/acme, acme-hr, v1", "hr-acme, acme/hr, v1", "hr-acme, acme-hr, v/1"})
  void givenANameWithASlash_whenMatched_thenFalseWhateverTheToken(
      String space, String airlock, String version) {
    // Arrange: the tokens these very names would be signed, the only ones that could match
    String ingest = AuditIngestToken.of(KEY, space, airlock, version);
    String code = AuditIngestToken.ofCode(KEY, space, airlock, version);

    // Act
    boolean asIngest = AuditIngestToken.matches(KEY, ingest, space, airlock, version);
    boolean asCode = AuditIngestToken.matchesCode(KEY, code, space, airlock, version);

    // Assert: no version has such a name
    assertThat(asIngest).isFalse();
    assertThat(asCode).isFalse();
  }

  @ParameterizedTest
  @CsvSource(
      nullValues = "NONE",
      value = {"NONE, acme-hr, v1", "hr-acme, NONE, v1", "hr-acme, acme-hr, NONE"})
  void givenAMissingName_whenMatched_thenFalseAndNoException(
      String space, String airlock, String version) {
    // Arrange: the tokens of the version named null where the name is missing, the text a missing
    // name is joined as
    String ingest =
        AuditIngestToken.of(
            KEY, String.valueOf(space), String.valueOf(airlock), String.valueOf(version));
    String code =
        AuditIngestToken.ofCode(
            KEY, String.valueOf(space), String.valueOf(airlock), String.valueOf(version));

    // Act
    boolean asIngest = AuditIngestToken.matches(KEY, ingest, space, airlock, version);
    boolean asCode = AuditIngestToken.matchesCode(KEY, code, space, airlock, version);

    // Assert
    assertThat(asIngest).isFalse();
    assertThat(asCode).isFalse();
  }

  @ParameterizedTest
  @NullAndEmptySource
  void givenNoKey_whenMatched_thenFalse(String key) {
    // Arrange: tokens of an install that has a key, since none is signed without one
    String ingest = AuditIngestToken.of(KEY, SPACE, AIRLOCK, VERSION);
    String code = AuditIngestToken.ofCode(KEY, SPACE, AIRLOCK, VERSION);

    // Act
    boolean asIngest = AuditIngestToken.matches(key, ingest, SPACE, AIRLOCK, VERSION);
    boolean asCode = AuditIngestToken.matchesCode(key, code, SPACE, AIRLOCK, VERSION);

    // Assert
    assertThat(asIngest).isFalse();
    assertThat(asCode).isFalse();
  }

  @ParameterizedTest
  @ValueSource(strings = {" ", "\t\n"})
  void givenABlankKey_whenMatchedWithTheTokensItWouldSign_thenFalse(String key) {
    // Arrange: a blank key signs like any other, so these are the tokens that would match
    String ingest = AuditIngestToken.of(key, SPACE, AIRLOCK, VERSION);
    String code = AuditIngestToken.ofCode(key, SPACE, AIRLOCK, VERSION);

    // Act
    boolean asIngest = AuditIngestToken.matches(key, ingest, SPACE, AIRLOCK, VERSION);
    boolean asCode = AuditIngestToken.matchesCode(key, code, SPACE, AIRLOCK, VERSION);

    // Assert: an install without a key admits no line and hands out no code
    assertThat(asIngest).isFalse();
    assertThat(asCode).isFalse();
  }

  @Test
  void givenNoToken_whenMatched_thenFalse() {
    // Arrange / Act
    boolean asIngest = AuditIngestToken.matches(KEY, null, SPACE, AIRLOCK, VERSION);
    boolean asCode = AuditIngestToken.matchesCode(KEY, null, SPACE, AIRLOCK, VERSION);

    // Assert
    assertThat(asIngest).isFalse();
    assertThat(asCode).isFalse();
  }
}
