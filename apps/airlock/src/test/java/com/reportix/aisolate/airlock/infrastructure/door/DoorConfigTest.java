package com.reportix.aisolate.airlock.infrastructure.door;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.airlock.domain.airlock.AirlockDefinition;
import com.reportix.aisolate.airlock.support.FakeToolClient;
import com.reportix.aisolate.airlock.support.TestAirlocks;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Which of a version's tools its door serves: those its MCP server lists, named as MCP allows. */
@ExtendWith(OutputCaptureExtension.class)
class DoorConfigTest {

  @Test
  void givenAVersionToolWhoseNameIsOutsideTheGrammar_whenTheDoorAddsItsTools_thenItIsLeftOut(
      CapturedOutput log) {
    // Arrange: the version and its MCP server both list it, so the grammar alone keeps it out; a
    // call naming it is refused as no request, so a door that listed it would offer what it refuses
    FakeToolClient toolServer =
        new FakeToolClient()
            .tool("read records", args -> FakeToolClient.evidence(1))
            .tool("read_records", args -> FakeToolClient.evidence(1, "own-record"));
    AirlockDefinition airlock =
        TestAirlocks.acmeHr(
            "7b2280eab4b5",
            "granite",
            List.of("read records", "read_records"),
            TestAirlocks.NO_HANDLERS);
    DoorConfig.Door door = new DoorConfig.Door(airlock, toolServer, null);

    // Act
    door.addTools();

    // Assert: the other tool is served, and the one left out is named in the pod's log
    assertThat(door.serves("read_records")).isTrue();
    assertThat(door.serves("read records")).isFalse();
    assertThat(log.getAll()).contains("hr-acme/acme-hr/v1", "read records");
  }
}
