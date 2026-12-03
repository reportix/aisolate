package com.reportix.aisolate.backend.infrastructure.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class KeyPurposeTest {

  @Test
  void givenThePurposes_whenTheirWireNamesAreRead_thenNoneHoldsABar() {
    // Arrange: a wrapped key's additional authenticated data is the purpose, a bar, the subject; a
    // subject may hold a bar, so it reads one way only while no purpose does
    KeyPurpose[] purposes = KeyPurpose.values();

    // Act
    Stream<String> wireNames = Arrays.stream(purposes).map(KeyPurpose::wire);

    // Assert
    assertThat(wireNames).noneMatch(wire -> wire.contains("|"));
  }

  @ParameterizedTest
  @CsvSource({"audit-text, AUDIT_TEXT", "memory, MEMORY"})
  void givenAWireName_whenRead_thenItsPurpose(String wire, KeyPurpose expected) {
    // Arrange: the name as person_keys.purpose holds it, which is not the constant's

    // Act
    KeyPurpose purpose = KeyPurpose.ofWire(wire);

    // Assert
    assertThat(purpose).isEqualTo(expected);
    assertThat(purpose.wire()).isEqualTo(wire);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"AUDIT_TEXT", "audit_text", ""})
  void givenAnyOtherValue_whenRead_thenRefused(String other) {
    // Arrange: the constant's own name and a near miss are not wire names

    // Act
    var read = assertThatThrownBy(() -> KeyPurpose.ofWire(other));

    // Assert
    read.isInstanceOf(IllegalArgumentException.class);
  }
}
