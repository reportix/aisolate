package com.reportix.aisolate.controller.render;

import static com.reportix.aisolate.config.Borrowed.AIRLOCK;
import static com.reportix.aisolate.config.Borrowed.CONNECTOR;

import java.util.List;

/**
 * What one version's pods read of lending, as its reconciler resolved it. The render writes it into
 * the version's lending Secret and its airlock pod's NetworkPolicy alone: nothing of it reaches a
 * pod template, so a lending made, changed or withdrawn restarts no pod.
 *
 * @param lent the borrowing airlocks this version lends to; empty unless it is its airlock's
 *     lending version
 * @param borrowed the lendings to this version's airlock
 */
public record LendingView(List<Lent> lent, List<Borrowed> borrowed) {

  public static final LendingView NONE = new LendingView(List.of(), List.of());

  public LendingView {
    lent = lent == null ? List.of() : List.copyOf(lent);
    borrowed = borrowed == null ? List.of() : List.copyOf(borrowed);
  }

  /**
   * A borrowing airlock this version lends to.
   *
   * @param tools the tools lent to it, in the order given
   * @param secretSha256 the lowercase hex SHA-256 of the lending's secret: the lending pod compares
   *     a header's hash with it and never holds the secret itself
   */
  public record Lent(String space, String airlock, List<String> tools, String secretSha256) {
    public Lent {
      tools = tools == null ? List.of() : List.copyOf(tools);
    }
  }

  /**
   * A lending to this version's airlock.
   *
   * @param version the label of the lending version, for example {@code v2}, whose airlock pod
   *     answers it
   * @param kind what the lending version is, {@link com.reportix.aisolate.config.Borrowed#AIRLOCK}
   *     or {@link com.reportix.aisolate.config.Borrowed#CONNECTOR}, from its document: the
   *     borrowing pod takes it from its file alone. Any other text, null included, is refused
   * @param secret the text the borrowing pod sends
   * @param tools those this version lists and may borrow, in the order given
   */
  public record Borrowed(
      String space,
      String airlock,
      String version,
      String kind,
      String secret,
      List<String> tools) {
    public Borrowed {
      // Every reader refuses a borrowed.json with another word in it, whole: refused here, a
      // regression in what feeds the view fails at render time instead. The value is never
      // echoed: with two text arguments swapped, it is the secret.
      if (!AIRLOCK.equals(kind) && !CONNECTOR.equals(kind)) {
        throw new IllegalArgumentException("kind must be " + AIRLOCK + " or " + CONNECTOR);
      }
      tools = tools == null ? List.of() : List.copyOf(tools);
    }

    /** Without the secret: a view logged or in an exception's message must not carry it. */
    @Override
    public String toString() {
      return "Borrowed[space="
          + space
          + ", airlock="
          + airlock
          + ", version="
          + version
          + ", kind="
          + kind
          + ", tools="
          + tools
          + "]";
    }
  }
}
