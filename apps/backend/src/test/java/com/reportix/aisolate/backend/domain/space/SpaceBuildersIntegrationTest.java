package com.reportix.aisolate.backend.domain.space;

import static org.assertj.core.api.Assertions.assertThat;

import com.reportix.aisolate.backend.BackendApplication;
import com.reportix.aisolate.backend.domain.Creator;
import com.reportix.aisolate.backend.support.BackendTestConfig;
import com.reportix.aisolate.backend.support.OwnDatabase;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.json.JsonMapper;

/**
 * A space's builders as a save stores them and its row keeps them. Each form is read from the JSON
 * of a request, as the API reads it, so a request that names no builders is one here too.
 */
@SpringBootTest(classes = BackendApplication.class)
// A database of its own: the other classes list every space there is.
@ContextConfiguration(initializers = {BackendTestConfig.class, OwnDatabase.class})
@TestPropertySource(properties = "aisolate.test.database=aisolate_space_builders")
class SpaceBuildersIntegrationTest {

  private static final Creator ANDREW = new Creator("andrew", "Andrew");

  @Autowired SpaceService service;
  @Autowired SpaceRepository spaces;
  @Autowired JdbcClient db;
  @Autowired JsonMapper json;

  @Test
  void givenASpaceSavedWithBuilders_whenReadBack_thenItsBuildersAreThere() {
    // Arrange: the first typed with capitals
    String id = unique();

    // Act
    Space saved =
        service.create(
            request(
                id,
                """
                "developers":["jasmine@example.com"],
                "builders":["Guest@Example.com","eric@example.com"]
                """),
            ANDREW);

    // Assert: in the order listed, lower-cased as the token's e-mail is when the two are compared,
    // by each way a space is read and in the row itself; the developers are another list
    List<String> builders = List.of("guest@example.com", "eric@example.com");
    assertThat(saved.builders()).isEqualTo(builders);
    assertThat(spaces.require(id).builders()).isEqualTo(builders);
    assertThat(spaces.list().stream().filter(space -> space.id().equals(id)))
        .singleElement()
        .extracting(Space::builders)
        .isEqualTo(builders);
    assertThat(storedBuilders(id)).isEqualTo("[\"guest@example.com\", \"eric@example.com\"]");
    assertThat(saved.developers()).containsExactly("jasmine@example.com");
  }

  @Test
  void givenASpaceStoredBeforeBuilders_whenRead_thenNoBuilders() {
    // Arrange: a definition without the key, as every space saved by an older release holds
    String id = unique();
    db.sql(
            "INSERT INTO spaces (id, name, definition) VALUES (?, 'HR',"
                + " '{\"developers\": [\"jasmine@example.com\"], \"roles\": [\"ceo\"]}'::jsonb)")
        .param(id)
        .update();

    // Act
    Space space = spaces.require(id);

    // Assert: nobody builds in it, and what it held reads as before
    assertThat(space.builders()).isEmpty();
    assertThat(space.developers()).containsExactly("jasmine@example.com");
    assertThat(space.roles()).containsExactly("ceo");
  }

  @Test
  void givenARequestWithoutBuilders_whenSaved_thenNoBuildersAndNoError() {
    // Arrange: what a page or a script written before spaces had builders sends
    String id = unique();

    // Act
    Space saved = service.create(request(id, "\"developers\":[\"jasmine@example.com\"]"), ANDREW);

    // Assert
    assertThat(saved.builders()).isEmpty();
    assertThat(storedBuilders(id)).isEqualTo("[]");
  }

  // Such a request knows of no builders: it must not take every builder off the space in silence.
  @Test
  void givenASpaceWithBuilders_whenUpdatedWithoutBuilders_thenTheyStay() {
    // Arrange
    String id = unique();
    service.create(
        request(id, "\"builders\":[\"guest@example.com\",\"eric@example.com\"]"), ANDREW);

    // Act: an edit of something else, by a request without the key
    Space updated =
        service.update(id, request(id, "\"developers\":[\"jasmine@example.com\"]"), null);

    // Assert: the edit is saved and the builders are who they were
    assertThat(updated.developers()).containsExactly("jasmine@example.com");
    assertThat(updated.builders()).containsExactly("guest@example.com", "eric@example.com");
    assertThat(spaces.require(id).builders())
        .containsExactly("guest@example.com", "eric@example.com");
  }

  @Test
  void givenASpaceWithBuilders_whenUpdatedWithAnEmptyList_thenNone() {
    // Arrange
    String id = unique();
    service.create(
        request(id, "\"builders\":[\"guest@example.com\",\"eric@example.com\"]"), ANDREW);

    // Act: the admin took everyone off the list
    Space updated = service.update(id, request(id, "\"builders\":[]"), null);

    // Assert
    assertThat(updated.builders()).isEmpty();
    assertThat(spaces.require(id).builders()).isEmpty();
  }

  /** The form of a request for the space {@code id}: its JSON, read as the API reads a body. */
  private SpaceFormDTO request(String id, String fields) {
    return json.readValue(
        "{\"id\":\"%s\",\"name\":\"HR\",%s}".formatted(id, fields), SpaceFormDTO.class);
  }

  /** The builders in the space's stored definition, as the row holds them. */
  private String storedBuilders(String id) {
    return db.sql("SELECT (definition -> 'builders')::text FROM spaces WHERE id = ?")
        .param(id)
        .query(String.class)
        .single();
  }

  private static String unique() {
    return "hr-" + UUID.randomUUID().toString().substring(0, 8);
  }
}
