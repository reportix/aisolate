package com.reportix.aisolate.backend.infrastructure.builder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

/** The builders' limits as the backend's properties bind them. */
class BuilderPropertiesTest {

  @Test
  void givenNoSetting_whenBound_thenTheDesignsDefaults() {
    // Arrange
    Binder binder = new Binder(new MapConfigurationPropertySource(Map.of()));

    // Act
    BuilderProperties limits = binder.bindOrCreate("aisolate.builder", BuilderProperties.class);

    // Assert
    assertThat(limits).isEqualTo(new BuilderProperties(3, 20, 7, 8000));
  }

  // A limit of 0 would refuse every build, and a negative one reads as none: neither is a setting.
  @ParameterizedTest
  @CsvSource({"max-drafts, 0", "max-published, 0", "idle-days, -1", "max-prompt-chars, 0"})
  void givenALimitBelowOne_whenBound_thenRefusedNamingIt(String key, String value) {
    // Arrange
    Binder binder =
        new Binder(new MapConfigurationPropertySource(Map.of("aisolate.builder." + key, value)));

    // Act
    Throwable refused =
        catchThrowable(() -> binder.bindOrCreate("aisolate.builder", BuilderProperties.class));

    // Assert
    assertThat(refused)
        .isInstanceOf(BindException.class)
        .rootCause()
        .hasMessage("aisolate.builder." + key + ": at least 1, not " + value);
  }
}
