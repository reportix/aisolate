package com.reportix.aisolate.backend.infrastructure.keys;

/** What a person's key is for. The purpose fixes the kind of key: one never has both. */
public enum KeyPurpose {
  AUDIT_TEXT("audit-text", Kind.KEY_PAIR),
  MEMORY("memory", Kind.DATA_KEY);

  public enum Kind {
    KEY_PAIR,
    DATA_KEY
  }

  private final String wire;
  private final Kind kind;

  KeyPurpose(String wire, Kind kind) {
    this.wire = wire;
    this.kind = kind;
  }

  /**
   * The name in {@code person_keys.purpose} and in a wrapped key's additional authenticated data.
   */
  public String wire() {
    return wire;
  }

  public Kind kind() {
    return kind;
  }

  public static KeyPurpose ofWire(String wire) {
    for (KeyPurpose purpose : values()) {
      if (purpose.wire.equals(wire)) {
        return purpose;
      }
    }
    throw new IllegalArgumentException("no key purpose " + wire);
  }
}
