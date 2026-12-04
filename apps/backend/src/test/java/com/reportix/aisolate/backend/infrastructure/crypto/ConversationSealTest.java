package com.reportix.aisolate.backend.infrastructure.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Address;
import com.reportix.aisolate.backend.infrastructure.crypto.ConversationSeal.Part;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class ConversationSealTest {

  static final SecretKey KEY =
      new SecretKeySpec(
          HexFormat.of()
              .parseHex("a0a1a2a3a4a5a6a7a8a9aaabacadaeafb0b1b2b3b4b5b6b7b8b9babbbcbdbebf"),
          "AES");
  // another person's: the bytes 01 to 20
  static final SecretKey ANOTHER_KEY =
      new SecretKeySpec(
          HexFormat.of()
              .parseHex("0102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f20"),
          "AES");
  static final Address ADDRESS =
      new Address(
          "hr-space",
          "hr-contracts",
          "9f1c2a7e-6b0d-4c8e-a1f3-5d2e8b7c4a10",
          1,
          "f3b0c442-98fc-4c1c-8b79-1d6f2a5e9c10");

  private static final String QUESTION = "And last year?";
  private static final byte[] PLAIN = QUESTION.getBytes(StandardCharsets.UTF_8);

  /** {@link #ADDRESS} for another person. */
  private static Address of(String subject) {
    return new Address(
        ADDRESS.space(), ADDRESS.airlock(), ADDRESS.conversationId(), ADDRESS.position(), subject);
  }

  /** {@link #ADDRESS} at another place. */
  private static Address at(String space, String airlock, String conversationId, long position) {
    return new Address(space, airlock, conversationId, position, ADDRESS.subject());
  }

  @Test
  void givenAQuestionSealedByTheFirstRelease_whenOpened_thenItStillOpens() {
    // Arrange: computed outside this code base, with the nonce 000102030405060708090a0b
    byte[] sealed =
        HexFormat.of()
            .parseHex(
                "000102030405060708090a0b7f82ad579173c981ee172a28c9dbc06340b81acca8597d6967d3c4f4287f");

    // Act
    byte[] plain = ConversationSeal.open(KEY, ADDRESS, Part.QUESTION, sealed);

    // Assert
    assertThat(new String(plain, StandardCharsets.UTF_8)).isEqualTo("And last year?");
  }

  @ParameterizedTest
  @MethodSource("texts")
  void givenAText_whenSealedAndOpened_thenTheSameBytes(byte[] plain) {
    // Arrange
    Part part = Part.QUESTION;

    // Act
    byte[] sealed = ConversationSeal.seal(KEY, ADDRESS, part, plain);
    byte[] opened = ConversationSeal.open(KEY, ADDRESS, part, sealed);

    // Assert: a 12-byte nonce and a 16-byte tag around the text's own length
    assertThat(opened).isEqualTo(plain);
    assertThat(sealed).hasSize(plain.length + 28);
  }

  /** Named: a test report would print the longest in full. */
  static Stream<Arguments> texts() {
    String manyScripts = "¿Y el año pasado? 昨年は";
    // the longest question the backend takes
    byte[] longest = new byte[16_384];
    Arrays.fill(longest, (byte) 'q');
    return Stream.of(
        arguments(named(QUESTION, PLAIN)),
        arguments(named(manyScripts, manyScripts.getBytes(StandardCharsets.UTF_8))),
        arguments(named("16,384 bytes", longest)));
  }

  @Test
  void givenOneText_whenSealedTwice_thenTheNoncesAndTheBytesDiffer() {
    // Arrange: a nonce used twice under one key gives away the XOR of two texts and lets tags be
    // forged
    byte[] plain = PLAIN;

    // Act
    byte[] first = ConversationSeal.seal(KEY, ADDRESS, Part.QUESTION, plain);
    byte[] second = ConversationSeal.seal(KEY, ADDRESS, Part.QUESTION, plain);

    // Assert
    assertThat(Arrays.copyOf(first, 12)).isNotEqualTo(Arrays.copyOf(second, 12));
    assertThat(Arrays.copyOfRange(first, 12, first.length))
        .isNotEqualTo(Arrays.copyOfRange(second, 12, second.length));
  }

  @ParameterizedTest
  @MethodSource("otherAddresses")
  void givenASealedText_whenOpenedAtAnotherAddress_thenItDoesNotOpen(Address address, Part part) {
    // Arrange
    byte[] sealed = ConversationSeal.seal(KEY, ADDRESS, Part.QUESTION, PLAIN);

    // Act
    var opened = assertThatThrownBy(() -> ConversationSeal.open(KEY, address, part, sealed));

    // Assert
    opened.isInstanceOf(ConversationUnreadableException.class);
  }

  static Stream<Arguments> otherAddresses() {
    String space = ADDRESS.space();
    String airlock = ADDRESS.airlock();
    String id = ADDRESS.conversationId();
    return Stream.of(
        arguments(named("another space", at("fin-space", airlock, id, 1)), Part.QUESTION),
        arguments(named("another airlock", at(space, "hr-policies", id, 1)), Part.QUESTION),
        arguments(named("another conversation", at(space, airlock, "default", 1)), Part.QUESTION),
        arguments(named("another position", at(space, airlock, id, 2)), Part.QUESTION),
        arguments(named("another part", ADDRESS), Part.ANSWER),
        arguments(
            named("another subject", of("0b7e1c1d-3f5a-4a52-9d0e-6c1f8a2b4e77")), Part.QUESTION));
  }

  @Test
  void givenASealedText_whenOpenedUnderAnotherKey_thenItDoesNotOpen() {
    // Arrange: the same place and the same subject, so nothing but the key can refuse
    byte[] sealed = ConversationSeal.seal(KEY, ADDRESS, Part.QUESTION, PLAIN);

    // Act
    var opened =
        assertThatThrownBy(
            () -> ConversationSeal.open(ANOTHER_KEY, ADDRESS, Part.QUESTION, sealed));

    // Assert
    opened.isInstanceOf(ConversationUnreadableException.class);
  }

  /**
   * The first three because the additional authenticated data is joined with {@code |} and names
   * the part before the subject.
   */
  @ParameterizedTest
  @ValueSource(strings = {"auth0|abc", "question|x", "x|question", "jürgen@例え.example"})
  void givenAnAwkwardSubject_whenSealed_thenItOpensForThatSubjectAlone(String subject) {
    // Arrange
    Address awkward = of(subject);

    // Act
    byte[] sealed = ConversationSeal.seal(KEY, awkward, Part.QUESTION, PLAIN);
    byte[] opened = ConversationSeal.open(KEY, awkward, Part.QUESTION, sealed);

    // Assert
    assertThat(opened).isEqualTo(PLAIN);
    assertThat(List.of("abc", "x", ADDRESS.subject()))
        .allSatisfy(another ->
            assertThatThrownBy(() -> ConversationSeal.open(KEY, of(another), Part.QUESTION, sealed))
                .isInstanceOf(ConversationUnreadableException.class));
  }

  @ParameterizedTest
  @EnumSource(Flipped.class)
  void givenASealedText_whenAByteIsFlipped_thenItDoesNotOpen(Flipped flipped) {
    // Arrange
    byte[] damaged = flipped.in(ConversationSeal.seal(KEY, ADDRESS, Part.QUESTION, PLAIN));

    // Act
    var opened =
        assertThatThrownBy(() -> ConversationSeal.open(KEY, ADDRESS, Part.QUESTION, damaged));

    // Assert
    opened.isInstanceOf(ConversationUnreadableException.class);
  }

  /** Which byte of a sealed text is flipped, alone: in the nonce, the ciphertext or the tag. */
  enum Flipped {
    FIRST,
    MIDDLE,
    LAST;

    byte[] in(byte[] sealed) {
      int at =
          switch (this) {
            case FIRST -> 0;
            case MIDDLE -> sealed.length / 2;
            case LAST -> sealed.length - 1;
          };
      byte[] damaged = sealed.clone();
      damaged[at] ^= 1;
      return damaged;
    }
  }

  @ParameterizedTest
  @NullSource
  @MethodSource("tooFewBytes")
  void givenTooFewBytes_whenOpened_thenItDoesNotOpen(byte[] sealed) {
    // Arrange
    Part part = Part.QUESTION;

    // Act
    var opened = assertThatThrownBy(() -> ConversationSeal.open(KEY, ADDRESS, part, sealed));

    // Assert
    opened.isInstanceOf(ConversationUnreadableException.class);
  }

  /** 12: a nonce and nothing after it; 27: one byte short of a nonce and a tag. */
  static Stream<Arguments> tooFewBytes() {
    return Stream.of(
        arguments(named("no byte", new byte[0])),
        arguments(named("12 bytes", new byte[12])),
        arguments(named("27 bytes", new byte[27])));
  }

  @Test
  void givenATextThatDoesNotOpen_whenRefused_thenTheRefusalCarriesNoTextAndNoKey() {
    // Arrange
    byte[] damaged = Flipped.LAST.in(ConversationSeal.seal(KEY, ADDRESS, Part.QUESTION, PLAIN));

    // Act
    Throwable refusal =
        catchThrowable(() -> ConversationSeal.open(KEY, ADDRESS, Part.QUESTION, damaged));

    // Assert: nor whose conversation it is, which a log line may not carry either
    assertThat(refusal).isInstanceOf(ConversationUnreadableException.class);
    assertThat(said(refusal))
        .doesNotContainIgnoringCase(QUESTION)
        .doesNotContainIgnoringCase(writings(PLAIN))
        .doesNotContainIgnoringCase(writings(KEY.getEncoded()))
        .doesNotContain(ADDRESS.conversationId(), ADDRESS.subject());
  }

  @ParameterizedTest
  @MethodSource("keysNotOf256Bits")
  void givenAKeyNotOf256Bits_whenSealedOrOpened_thenRefusedWithoutTheKeyOrTheText(byte[] bytes) {
    // Arrange
    SecretKey unusable = new SecretKeySpec(bytes, "AES");
    byte[] sealed = ConversationSeal.seal(KEY, ADDRESS, Part.QUESTION, PLAIN);

    // Act
    Throwable sealing =
        catchThrowable(() -> ConversationSeal.seal(unusable, ADDRESS, Part.QUESTION, PLAIN));
    Throwable opening =
        catchThrowable(() -> ConversationSeal.open(unusable, ADDRESS, Part.QUESTION, sealed));

    // Assert: the key's fault and not the stored text's, which a caller that skips the texts that
    // do not open must not take for one of them
    assertThat(Arrays.asList(sealing, opening))
        .allSatisfy(refusal -> {
          assertThat(refusal).isInstanceOf(IllegalStateException.class);
          assertThat(said(refusal))
              .doesNotContainIgnoringCase(QUESTION)
              .doesNotContainIgnoringCase(writings(PLAIN))
              .doesNotContainIgnoringCase(writings(bytes));
        });
  }

  /**
   * The JDK takes the first and the last, and would seal under AES-128 and AES-192: the memory key
   * is 32 bytes, for AES-256. The bytes count up from c0.
   */
  static Stream<Arguments> keysNotOf256Bits() {
    return Stream.of(
        arguments(named("16 bytes, AES-128's", fromC0(16))),
        arguments(named("20 bytes, which no AES takes", fromC0(20))),
        arguments(named("24 bytes, AES-192's", fromC0(24))));
  }

  private static byte[] fromC0(int length) {
    byte[] bytes = new byte[length];
    for (int i = 0; i < length; i++) {
      bytes[i] = (byte) (0xc0 + i);
    }
    return bytes;
  }

  /** What a line that logs the refusal would hold: its own words and its cause's. */
  private static String said(Throwable refusal) {
    Throwable cause = refusal.getCause();
    return refusal + "\n" + (cause == null ? "" : cause);
  }

  /** The forms bytes take in a message by accident; the last is what Java makes of an array. */
  private static String[] writings(byte[] bytes) {
    return new String[] {
      HexFormat.of().formatHex(bytes),
      Base64.getEncoder().encodeToString(bytes),
      Arrays.toString(bytes)
    };
  }

  @ParameterizedTest
  @MethodSource("addressesNoTextIsBoundTo")
  void givenAnAddressNoTextIsBoundTo_whenSealedOrOpened_thenRefused(Address address) {
    // Arrange
    byte[] sealed = ConversationSeal.seal(KEY, ADDRESS, Part.QUESTION, PLAIN);

    // Act
    Throwable sealing =
        catchThrowable(() -> ConversationSeal.seal(KEY, address, Part.QUESTION, PLAIN));
    Throwable opening =
        catchThrowable(() -> ConversationSeal.open(KEY, address, Part.QUESTION, sealed));

    // Assert: the caller's fault and not a text that does not open; and the refusal does not
    // repeat the conversation id, which a log line may not carry
    assertThat(Arrays.asList(sealing, opening))
        .allSatisfy(refusal ->
            assertThat(refusal)
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageNotContaining(String.valueOf(address.conversationId())));
  }

  /**
   * A bar in a field before the subject would let one text be read at two places: sealed in the
   * airlock {@code c} of the space {@code a|b}, it would open in the airlock {@code b|c} of the
   * space {@code a}. A missing field is written as {@code null} and a lone surrogate as {@code ?},
   * which are the names of other places and of another person. Named: a test report writes a lone
   * surrogate as {@code ?} too.
   */
  static Stream<Arguments> addressesNoTextIsBoundTo() {
    String space = ADDRESS.space();
    String airlock = ADDRESS.airlock();
    String id = ADDRESS.conversationId();
    return Stream.of(
        arguments(named("a bar in the space", at("a|b", "c", id, 1))),
        arguments(named("a bar in the airlock", at("a", "b|c", id, 1))),
        arguments(named("a bar in the conversation id", at(space, airlock, "abcd|efgh", 1))),
        arguments(named("no space", at(null, airlock, id, 1))),
        arguments(named("no airlock", at(space, null, id, 1))),
        arguments(named("no conversation id", at(space, airlock, null, 1))),
        arguments(named("a lone surrogate in the space", at("hr\uD800", airlock, id, 1))),
        arguments(named("a lone surrogate in the airlock", at(space, "hr\uD800", id, 1))),
        arguments(
            named(
                "a lone surrogate in the conversation id", at(space, airlock, "abcdefg\uDC00", 1))),
        arguments(named("no subject", of(null))),
        arguments(named("a blank subject", of(" "))),
        arguments(named("a lone surrogate in the subject", of("a\uD800"))));
  }

  @ParameterizedTest
  @CsvSource({"QUESTION, question", "ANSWER, answer"})
  void givenAPart_whenItsWireNameIsRead_thenTheNameSealedTextsAreBoundTo(Part part, String wire) {
    // Arrange: the name is in every sealed text's additional authenticated data; another name,
    // or one that holds a bar, and no stored text opens

    // Act
    String name = part.wire();

    // Assert
    assertThat(name).isEqualTo(wire);
  }
}
