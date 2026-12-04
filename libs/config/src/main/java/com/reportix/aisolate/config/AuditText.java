package com.reportix.aisolate.config;

/**
 * platform.audit.text: whether the pods of an install with a backend seal their lines' text. The
 * one reading of the setting the backend, the controller and the Java airlock pod share, so none of
 * them takes a value another refuses. Install-wide: no space, airlock or version changes it.
 */
public enum AuditText {
  /** Each line's text sealed with the asker's key: the default. */
  SEALED("sealed"),
  /** Each line's text in clear, for development only. */
  CLEAR("clear");

  private final String json;

  AuditText(String json) {
    this.json = json;
  }

  /**
   * Null or blank: SEALED, so an absent setting never makes an install clear. Exactly {@code
   * sealed} or {@code clear} otherwise: a near miss ({@code Clear}, {@code " clear"}) is refused
   * rather than read as either, and the refusal stops whatever is starting with it.
   *
   * @throws IllegalArgumentException for any other value, naming it: a setting, never a person's
   *     text
   */
  public static AuditText of(String value) {
    if (value == null || value.isBlank()) return SEALED;
    for (AuditText mode : values()) {
      if (mode.json.equals(value)) return mode;
    }
    throw new IllegalArgumentException(
        "AISOLATE_AUDIT_TEXT must be sealed or clear, not \"" + value + "\"");
  }

  /** sealed or clear, as the line's text and the setting write it. */
  public String json() {
    return json;
  }
}
