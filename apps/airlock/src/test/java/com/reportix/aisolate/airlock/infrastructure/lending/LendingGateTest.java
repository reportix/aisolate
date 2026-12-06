package com.reportix.aisolate.airlock.infrastructure.lending;

import static com.reportix.aisolate.airlock.support.LentFixture.SECRET;
import static com.reportix.aisolate.airlock.support.LentFixture.UNKNOWN_SECRET;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Named.named;
import static org.junit.jupiter.params.provider.Arguments.arguments;

import com.reportix.aisolate.airlock.support.LentFixture;
import com.reportix.aisolate.config.Lent;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.RequestDispatcher;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/** Check 1 of the lending entry on requests as the container hands them over. */
class LendingGateTest {

  private static final int LENDING_PORT = 8082;

  @TempDir Path lending;

  private LendingGate gate;

  @BeforeEach
  void theControllersFile() throws IOException {
    LentFixture.write(lending);
    gate = new LendingGate(lending.toString(), () -> LENDING_PORT);
  }

  @Test
  void givenTheRightSecretOnTheLendingPort_whenProven_thenItsEntry() {
    // Arrange
    MockHttpServletRequest request = onPort(LENDING_PORT, SECRET);

    // Act
    boolean onPort = gate.onPort(request);
    Optional<Lent.Entry> proven = gate.proven(request);

    // Assert
    assertThat(onPort).isTrue();
    assertThat(proven)
        .hasValueSatisfying(entry -> {
          assertThat(entry.space()).isEqualTo("planning");
          assertThat(entry.airlock()).isEqualTo("workforce-cost");
          assertThat(entry.tools()).containsExactly("read_records", "count_records");
        });
  }

  @ParameterizedTest
  @ValueSource(ints = {8080, 9464, 80})
  void givenTheRightSecretOnAnotherPort_whenProven_thenEmpty(int port) {
    // Arrange
    MockHttpServletRequest request = onPort(port, SECRET);

    // Act
    boolean onPort = gate.onPort(request);
    Optional<Lent.Entry> proven = gate.proven(request);

    // Assert
    assertThat(onPort).isFalse();
    assertThat(proven).isEmpty();
  }

  /** The header's fields, each one value as the container hands it over. */
  static Stream<Arguments> fieldsOtherThanOneSecret() {
    return Stream.of(
        arguments(named("no field", List.of())),
        arguments(named("the secret twice", List.of(SECRET, SECRET))),
        arguments(named("right then wrong", List.of(SECRET, UNKNOWN_SECRET))),
        arguments(named("wrong then right", List.of(UNKNOWN_SECRET, SECRET))),
        arguments(named("both in one field", List.of(SECRET + ", " + UNKNOWN_SECRET))),
        arguments(named("a trailing space", List.of(SECRET + " "))),
        arguments(named("an empty field", List.of(""))),
        arguments(named("a secret the file holds no hash of", List.of(UNKNOWN_SECRET))));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("fieldsOtherThanOneSecret")
  void givenTheHeaderOtherThanOnceWithTheSecret_whenProven_thenEmpty(List<String> fields) {
    // Arrange
    MockHttpServletRequest request = onPort(LENDING_PORT);
    fields.forEach(field -> request.addHeader(LendingGate.SECRET_HEADER, field));

    // Act / Assert
    assertThat(gate.proven(request)).isEmpty();
  }

  @Test
  void givenOneRequest_whenProvenTwice_thenTheFileIsReadOnce() throws IOException {
    // Arrange: one request proven, one not, then the file gone
    MockHttpServletRequest proven = onPort(LENDING_PORT, SECRET);
    MockHttpServletRequest unproven = onPort(LENDING_PORT, UNKNOWN_SECRET);
    Optional<Lent.Entry> first = gate.proven(proven);
    Optional<Lent.Entry> firstUnproven = gate.proven(unproven);
    Files.delete(lending.resolve(Lent.FILE));

    // Act
    Optional<Lent.Entry> again = gate.proven(proven);
    Optional<Lent.Entry> unprovenAgain = gate.proven(unproven);
    Optional<Lent.Entry> aNewRequest = gate.proven(onPort(LENDING_PORT, SECRET));

    // Assert: each request's own reading answers it; a new request reads the file anew
    assertThat(first).isPresent();
    assertThat(again).isEqualTo(first);
    assertThat(firstUnproven).isEmpty();
    assertThat(unprovenAgain).isEmpty();
    assertThat(aNewRequest).isEmpty();
  }

  @Test
  void givenAnUnprovenRequest_whenTheFileLendsToItAfterwards_thenItStaysUnproven()
      throws IOException {
    // Arrange: no file at the first reading
    Files.delete(lending.resolve(Lent.FILE));
    MockHttpServletRequest request = onPort(LENDING_PORT, SECRET);
    Optional<Lent.Entry> first = gate.proven(request);
    LentFixture.write(lending);

    // Act
    Optional<Lent.Entry> again = gate.proven(request);

    // Assert: the trace filter and the port's filter judge one reading
    assertThat(first).isEmpty();
    assertThat(again).isEmpty();
  }

  @Test
  void givenAProvenRequest_whenItsAttributesAreRead_thenNoneHoldsTheSecret() {
    // Arrange
    MockHttpServletRequest request = onPort(LENDING_PORT, SECRET);

    // Act
    gate.proven(request);

    // Assert: the answer is kept, never the value
    assertThat(Collections.list(request.getAttributeNames())).isNotEmpty();
    assertThat(Collections.list(request.getAttributeNames()))
        .allSatisfy(name -> {
          assertThat(name).doesNotContain(SECRET);
          assertThat(Objects.toString(request.getAttribute(name))).doesNotContain(SECRET);
        });
  }

  static Stream<Arguments> requestsAndWhetherTheyAreProvenAtTheEntry() {
    return Stream.of(
        arguments(named("the secret, the entry's path", onPort(LENDING_PORT, SECRET)), true),
        arguments(
            named("the secret, another path", at(onPort(LENDING_PORT, SECRET), "/lending/mcp/")),
            false),
        arguments(named("the secret, the root", at(onPort(LENDING_PORT, SECRET), "/")), false),
        arguments(
            named("an unknown secret, the entry's path", onPort(LENDING_PORT, UNKNOWN_SECRET)),
            false),
        arguments(named("the secret on another port", onPort(8080, SECRET)), false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("requestsAndWhetherTheyAreProvenAtTheEntry")
  void givenARequest_whenAskedWhetherProvenAtTheEntry_thenTheSecretAndThePathBothCount(
      MockHttpServletRequest request, boolean expected) {
    // Act
    boolean provenAtTheEntry = gate.provenAtTheEntry(request);

    // Assert
    assertThat(provenAtTheEntry).isEqualTo(expected);
  }

  static Stream<Arguments> errorDispatches() {
    return Stream.of(
        arguments(named("of the entry's path", "/lending/mcp"), true),
        arguments(named("of another path", "/WEB-INF/x"), false),
        arguments(named("whose path the container did not keep", null), false));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("errorDispatches")
  void givenAnErrorDispatch_whenAskedWhetherAtTheEntry_thenThePathTheRequestArrivedWith(
      String arrivedWith, boolean expected) {
    // Arrange: Tomcat forwards an error to /error and keeps the decoded path the request arrived
    // with; its raw URI is given another text, so that which of the two is read shows
    MockHttpServletRequest request = at(onPort(LENDING_PORT, SECRET), "/error");
    request.setDispatcherType(DispatcherType.ERROR);
    request.setAttribute(RequestDispatcher.FORWARD_SERVLET_PATH, arrivedWith);
    request.setAttribute(RequestDispatcher.ERROR_REQUEST_URI, "/lending/%6Dcp");

    // Act
    boolean atTheEntry = LendingGate.atTheEntry(request);
    boolean provenAtTheEntry = gate.provenAtTheEntry(request);

    // Assert
    assertThat(atTheEntry).isEqualTo(expected);
    assertThat(provenAtTheEntry).isEqualTo(expected);
  }

  @Test
  void givenAResponseThePodHasWrittenOn_whenNotFound_thenDecision2sDocumentAlone()
      throws IOException {
    // Arrange: a header of the pod's and a body begun
    MockHttpServletResponse response = new MockHttpServletResponse();
    response.setHeader("x-aisolate-revision", "r1");
    response.setHeader("WWW-Authenticate", "Bearer");
    response.setStatus(401);
    response.getOutputStream().write("partial".getBytes(StandardCharsets.UTF_8));

    // Act
    LendingGate.notFound(response);

    // Assert
    assertThat(response.getStatus()).isEqualTo(404);
    assertThat(response.getHeaderNames()).containsOnly("Content-Type", "Content-Length");
    assertThat(response.getHeader("Content-Type")).isEqualTo("application/problem+json");
    assertThat(response.getContentAsString()).isEqualTo("{\"status\":404,\"title\":\"Not Found\"}");
  }

  /** The request as the container decoded it to that path. */
  private static MockHttpServletRequest at(MockHttpServletRequest request, String path) {
    request.setRequestURI(path);
    request.setServletPath(path);
    return request;
  }

  /** A request that came in on that port, its secret's header given once per value. */
  private static MockHttpServletRequest onPort(int port, String... secrets) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", LendingGate.PATH);
    request.setServletPath(LendingGate.PATH);
    request.setLocalPort(port);
    for (String secret : secrets) {
      request.addHeader(LendingGate.SECRET_HEADER, secret);
    }
    return request;
  }
}
