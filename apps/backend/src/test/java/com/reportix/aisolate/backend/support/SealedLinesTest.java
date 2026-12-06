package com.reportix.aisolate.backend.support;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.infrastructure.crypto.AuditTextOpener;
import java.nio.file.Path;
import java.security.interfaces.RSAPrivateKey;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link SealedLines#sealedExample}, which the tests use for the example lines the vectors hold no
 * case of, held to the pods' sealing: where the vectors seal the same line, the two agree, and the
 * backend opens what it seals.
 */
class SealedLinesTest {

  @Test
  void givenTheLentCallsExample_whenSealedHere_thenTheVectorsLineButForEachPartsNonceAndCiphertext()
      throws Exception {
    // Arrange: the case tool-call-lent of sealing.json seals this very line, as both pods do
    ObjectNode vector = read(SealedLines.sealed("tool-call-lent"));

    // Act
    ObjectNode example = read(SealedLines.sealedExample("tool-call-lent.json", Map.of()));

    // Assert: a part sealed here takes a nonce of its own at random, as a pod's does, where the
    // vectors fix theirs to give the same bytes in both runtimes; the ciphertext differs with the
    // nonce. Both differ by construction, so each part is held by what it opens to, and every
    // other byte of the line, its fields' order, its wrap and its key id included, is the vector's
    assertThat(AuditTextOpener.open(example, privateKey()))
        .isEqualTo(AuditTextOpener.open(vector, privateKey()))
        .containsOnlyKeys("tools[0].args");
    assertThat(withoutNoncesAndCiphertexts(example)).isEqualTo(withoutNoncesAndCiphertexts(vector));
  }

  @Test
  void givenTheLentRefusalsExample_whenSealedHere_thenItOpensToItsArguments() throws Exception {
    // Arrange: the vectors hold no lent refusal, which is why the tests seal this one here
    JsonNode written =
        SealedLines.JSON.readTree(
            Path.of(System.getProperty("aisolate.conformance.dir"), "audit", "refusal-lent.json")
                .toFile());

    // Act
    Map<String, JsonNode> opened =
        AuditTextOpener.open(
            read(SealedLines.sealedExample("refusal-lent.json", Map.of())), privateKey());

    // Assert: the refused call's arguments, its one part, as the pod sealed them
    assertThat(opened)
        .containsExactly(Map.entry("tools[0].args", written.path("tools").path(0).path("args")));
  }

  private static ObjectNode read(String line) {
    return (ObjectNode) SealedLines.JSON.readTree(line);
  }

  /** The line as text, each part's nonce and ciphertext left out of it. */
  private static String withoutNoncesAndCiphertexts(ObjectNode line) {
    ObjectNode copy = line.deepCopy();
    for (JsonNode field : copy.path("sealed").path("parts")) {
      if (field.isArray()) {
        field.forEach(SealedLinesTest::strip);
      } else {
        strip(field);
      }
    }
    return SealedLines.JSON.writeValueAsString(copy);
  }

  /** A call that recorded no arguments has no part: null in its place, nothing to leave out. */
  private static void strip(JsonNode part) {
    if (part instanceof ObjectNode sealed) {
      sealed.remove("n");
      sealed.remove("c");
    }
  }

  private static RSAPrivateKey privateKey() {
    return AuditTextOpener.privateKey(
        Base64.getDecoder()
            .decode(SealedLines.vectors().path("key").path("private_key").asString()));
  }
}
