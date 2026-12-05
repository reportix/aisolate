package com.reportix.aisolate.controller.render;

import com.reportix.aisolate.controller.release.Lendings;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A lending's secret: the text the borrowing pod sends, whose SHA-256 the lending pod checks. Each
 * lending has one Secret, {@code lending.<lender>.<borrower>}, which the lending Airlock's
 * reconciler alone makes, keeps and removes, owned by that Airlock so the cluster deletes it with
 * the Airlock. A value is read back only from a Secret that Airlock owns by uid: one written by
 * hand, or left by an earlier Airlock of the same name, lends nothing.
 *
 * <p>The value goes nowhere but the Secret's data: no log, status, event or exception message here
 * holds it.
 */
public final class LendingSecrets {

  public static final String BORROWER = "aisolate.dev/borrower";
  public static final String ROLE_LENDING = "lending";

  /** The lending's secret as the borrowing pod sends it. */
  public static final String SECRET = "secret";

  /** The lending as resolved, as JSON: written for the event it makes, read back by nobody. */
  public static final String LENDING = "lending";

  private static final int RANDOM_BYTES = 32;

  /** 32 bytes as base64url without padding: a header carries the text as it is. */
  private static final Pattern SHAPE = Pattern.compile("[A-Za-z0-9_-]{43}");

  private static final JsonMapper JSON = JsonMapper.builder().build();

  /** 43 characters: base64url without padding of 32 bytes of the given randomness. */
  public static String newSecret(SecureRandom random) {
    byte[] bytes = new byte[RANDOM_BYTES];
    random.nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  /** Whether the text is 43 characters of the base64url alphabet. */
  public static boolean isSecret(String text) {
    return text != null && SHAPE.matcher(text).matches();
  }

  /** Lowercase hex SHA-256 of the text's ASCII bytes. */
  public static String sha256Hex(String secret) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256")
                  .digest(secret.getBytes(StandardCharsets.US_ASCII)));
    } catch (NoSuchAlgorithmException e) {
      // Every Java platform has SHA-256: this names the algorithm, never the text
      throw new IllegalStateException(e);
    }
  }

  /** The Secret of one lending: Opaque, in the namespace, owned by the lending Airlock. */
  public static Secret build(
      Lendings.Live lending, String secret, OwnerReference lender, String namespace) {
    return new SecretBuilder()
        .withNewMetadata()
        .withName(lending.secretName())
        .withNamespace(namespace)
        .withLabels(
            Map.of(
                Renderer.MANAGED_BY,
                "controller",
                Renderer.ROLE,
                ROLE_LENDING,
                Renderer.AIRLOCK,
                lending.lender(),
                BORROWER,
                lending.borrower()))
        .withOwnerReferences(lender)
        .endMetadata()
        .withType("Opaque")
        .withData(Map.of(SECRET, encode(secret), LENDING, encode(toJson(lending))))
        .build();
  }

  /**
   * The Secrets of {@code live} by name alone, holding no value: what the prune keeps, known before
   * any of them is read or written.
   */
  public static List<HasMetadata> named(List<Lendings.Live> live) {
    return live.stream()
        .<HasMetadata>map(lending ->
            new SecretBuilder()
                .withNewMetadata()
                .withName(lending.secretName())
                .endMetadata()
                .build())
        .toList();
  }

  /**
   * The secret a lending Secret holds, or null unless the lending Airlock of that uid owns it and
   * it is one. The uid, not the name: an Airlock deleted and made again is a new lending Airlock.
   */
  public static String read(Secret found, Lendings.Live lending, String lenderUid) {
    boolean owned =
        lenderUid != null
            && found.getMetadata().getOwnerReferences().stream()
                .anyMatch(owner ->
                    "Airlock".equals(owner.getKind())
                        && lending.lender().equals(owner.getName())
                        && lenderUid.equals(owner.getUid()));
    String held = found.getData() == null ? null : found.getData().get(SECRET);
    if (!owned || held == null) {
      return null;
    }
    try {
      String secret = new String(Base64.getDecoder().decode(held), StandardCharsets.US_ASCII);
      return isSecret(secret) ? secret : null;
    } catch (IllegalArgumentException e) {
      // Not base64: not a value this controller wrote
      return null;
    }
  }

  /** Built by the mapper, not by hand, so every string is escaped; keys in an operator's order. */
  private static String toJson(Lendings.Live lending) {
    ObjectNode json = JSON.createObjectNode();
    json.putObject("lender")
        .put("space", lending.lenderSpace())
        .put("airlock", lending.lender())
        .put("version", lending.version());
    json.putObject("borrower")
        .put("space", lending.borrowerSpace())
        .put("airlock", lending.borrower());
    ArrayNode tools = json.putArray("tools");
    lending.tools().forEach(tools::add);
    return JSON.writeValueAsString(json);
  }

  /** As Kubernetes holds a Secret's data. */
  private static String encode(String text) {
    return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
  }

  private LendingSecrets() {}
}
