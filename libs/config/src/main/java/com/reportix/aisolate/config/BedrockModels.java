package com.reportix.aisolate.config;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * The rules of a {@code bedrock} model that the loader, the backend and the controller share: the
 * AWS Region its URL names, where Bedrock processes its requests, and whether the install's {@code
 * platform.llms.bedrock.crossRegion} admits it. Pinned by {@code
 * conformance/cases/llm/bedrock.json}.
 */
public final class BedrockModels {

  public static final String REGION_RULE =
      "names no AWS Region: a Bedrock URL's host holds bedrock-runtime.<region>, as in"
          + " https://bedrock-runtime.eu-central-1.amazonaws.com";

  /**
   * The geography codes an inference profile id starts with, measured on 2026-12-02. One AWS adds
   * later makes its profiles unknown, which a restricting setting refuses: a list fallen behind
   * refuses a model, it never admits one wrongly.
   */
  public static final List<String> GEOGRAPHIES =
      List.of("us", "us-gov", "eu", "apac", "au", "jp", "ca");

  /** The providers a plain model id starts with, measured on 2026-12-02; the same holds. */
  public static final List<String> MODEL_PROVIDERS =
      List.of(
          "ai21",
          "amazon",
          "anthropic",
          "cohere",
          "deepseek",
          "google",
          "luma",
          "meta",
          "minimax",
          "mistral",
          "moonshot",
          "moonshotai",
          "nvidia",
          "openai",
          "qwen",
          "stability",
          "twelvelabs",
          "writer",
          "xai",
          "zai");

  private static final Pattern REGION = Pattern.compile("[a-z]{2}(-[a-z]+)+-[0-9]+");

  /**
   * scheme://, an optional user, then a host not in brackets. {@link Urls#host} also reads a host
   * behind {@code jdbc:} and, leniently, in brackets (an IP literal, or malformed); Python's {@code
   * urlsplit} reads neither, so for both runtimes neither names a Region. The user is possessive:
   * backtracking past it would put the bracket check on the user.
   */
  private static final Pattern ENDPOINT =
      Pattern.compile("^[a-zA-Z][a-zA-Z0-9+.-]*://(?:[^@/?#;]*@)?+(?!\\[)");

  private BedrockModels() {}

  /**
   * The Region {@code url} names: the label after its host's first {@code bedrock-runtime} or
   * {@code bedrock-runtime-fips} label, which covers the public, FIPS and private (VPC) endpoints.
   * Null when the host names none, which {@link #REGION_RULE} refuses: the Region signs every
   * request.
   */
  public static String region(String url) {
    if (url == null || !ENDPOINT.matcher(url.trim()).lookingAt()) {
      return null;
    }
    String host = Urls.host(url);
    if (host == null) {
      return null;
    }
    String[] labels = host.toLowerCase(Locale.ROOT).split("\\.", -1);
    for (int i = 0; i < labels.length; i++) {
      if (labels[i].equals("bedrock-runtime") || labels[i].equals("bedrock-runtime-fips")) {
        return i + 1 < labels.length && REGION.matcher(labels[i + 1]).matches()
            ? labels[i + 1]
            : null;
      }
    }
    return null;
  }

  /** Where Bedrock processes a model's requests, as far as its id tells. */
  public enum Kind {
    /** A plain model id: in the Region of the URL. */
    MODEL_ID,
    /** A profile starting with one of {@link #GEOGRAPHIES}: in one of that geography's Regions. */
    GEOGRAPHY,
    /** A profile starting with {@code global}: in any commercial Region. */
    GLOBAL,
    /** An ARN, a profile the account made, or a provider or geography the lists do not hold. */
    UNKNOWN
  }

  /**
   * A model id's residency.
   *
   * @param geography the code of a {@link Kind#GEOGRAPHY} profile; null for the other kinds
   */
  public record Residency(Kind kind, String geography) {

    public static Residency of(String modelId) {
      if (modelId == null
          || modelId.isBlank()
          || modelId.startsWith("arn:")
          || modelId.indexOf('.') < 0) {
        return new Residency(Kind.UNKNOWN, null);
      }
      String first = modelId.substring(0, modelId.indexOf('.'));
      if (first.equals("global")) {
        return new Residency(Kind.GLOBAL, null);
      }
      if (GEOGRAPHIES.contains(first)) {
        return new Residency(Kind.GEOGRAPHY, first);
      }
      return new Residency(MODEL_PROVIDERS.contains(first) ? Kind.MODEL_ID : Kind.UNKNOWN, null);
    }

    /**
     * The sentence the model's form and the deploy show.
     *
     * @param region the Region of the model's URL ({@link BedrockModels#region}); null when it
     *     names none
     */
    public String notice(String modelId, String region) {
      return switch (kind) {
        case MODEL_ID ->
            modelId
                + " is a model id: requests are processed in the Region of its URL"
                + (region == null ? "." : ", " + region + ".");
        case GEOGRAPHY ->
            modelId
                + " is a geography profile: requests are processed in one of the Regions of its"
                + " geography, "
                + geography
                + ".";
        case GLOBAL ->
            modelId + " is a global profile: requests are processed in any commercial AWS Region.";
        case UNKNOWN ->
            modelId
                + " is no model id or profile AIsolate can place: AWS decides where requests are"
                + " processed.";
      };
    }
  }

  /** The install's {@code platform.llms.bedrock.crossRegion}: how far a request may travel. */
  public enum CrossRegion {
    ANY,
    GEOGRAPHY,
    NONE;

    /** The setting as the install writes it. */
    public String value() {
      return name().toLowerCase(Locale.ROOT);
    }

    /**
     * The setting the install wrote, exactly.
     *
     * @throws IllegalArgumentException for anything but {@code any}, {@code geography} or {@code
     *     none}
     */
    public static CrossRegion of(String value) {
      for (CrossRegion setting : values()) {
        if (setting.value().equals(value)) {
          return setting;
        }
      }
      throw new IllegalArgumentException(
          "platform.llms.bedrock.crossRegion is any, geography or none, not \"" + value + "\"");
    }

    public boolean admits(Kind kind) {
      return switch (this) {
        case ANY -> true;
        case GEOGRAPHY -> kind == Kind.MODEL_ID || kind == Kind.GEOGRAPHY;
        case NONE -> kind == Kind.MODEL_ID;
      };
    }

    /** Why this setting refuses {@code modelId}; null when it admits it. */
    public String problem(String modelId) {
      Kind kind = Residency.of(modelId).kind();
      if (admits(kind)) {
        return null;
      }
      String what =
          switch (kind) {
            case GEOGRAPHY -> "a geography profile";
            case GLOBAL -> "a global profile";
            // Every setting admits a model id, so only an unknown id is left.
            default -> "no model id or profile AIsolate can place";
          };
      return modelId
          + " is "
          + what
          + ", which platform.llms.bedrock.crossRegion "
          + value()
          + " does not admit";
    }
  }
}
