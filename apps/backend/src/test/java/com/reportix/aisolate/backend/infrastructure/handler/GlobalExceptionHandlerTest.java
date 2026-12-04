package com.reportix.aisolate.backend.infrastructure.handler;

import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.reportix.aisolate.backend.domain.space.NotBuilderException;
import com.reportix.aisolate.backend.domain.space.NotDeveloperException;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

class GlobalExceptionHandlerTest {

  /** An endpoint whose check refuses the caller as {@code Access} does, by throwing. */
  @RestController
  static class Refusing {
    @GetMapping("/spaces/{spaceId}/{part}")
    void refuse(@PathVariable String spaceId, @PathVariable String part) {
      throw part.equals("building")
          ? new NotBuilderException(spaceId)
          : new NotDeveloperException(spaceId);
    }
  }

  private final MockMvc mvc =
      MockMvcBuilders.standaloneSetup(new Refusing())
          .setControllerAdvice(new GlobalExceptionHandler())
          .build();

  static Stream<Arguments> refusals() {
    return Stream.of(
        arguments(
            named("who is no developer of the space", "airlocks"),
            "You are not a developer of space hr-acme: ask its admin to add you as Developer."),
        arguments(
            named("who is no builder of the space", "building"),
            "You are not a builder of space hr-acme: ask its admin to add you as Builder."));
  }

  @ParameterizedTest(name = "a caller {0}")
  @MethodSource("refusals")
  void givenACallerTheSpaceDoesNotList_whenRefused_then403SayingWhomToAsk(
      String part, String detail) throws Exception {
    // Arrange: the path decides which of the two refusals the check throws

    // Act
    var response = mvc.perform(get("/spaces/hr-acme/" + part));

    // Assert: a 403 with the sentence, where an unhandled exception would be a 500
    response.andExpect(status().isForbidden()).andExpect(jsonPath("$.detail").value(detail));
  }
}
