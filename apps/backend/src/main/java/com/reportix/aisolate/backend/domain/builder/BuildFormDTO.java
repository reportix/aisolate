package com.reportix.aisolate.backend.domain.builder;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.reportix.aisolate.backend.domain.airlock.VersionFormDTO;
import com.reportix.aisolate.config.Names;
import com.reportix.aisolate.identity.Emails;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import lombok.With;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.annotation.JsonNaming;

/**
 * A built version as its builder fills it in: the airlock and the version it is built from, its
 * name and description, and the three things a builder decides, which are the model that answers,
 * the prompt and the tools the model may call, with the testers who may ask it while it is a draft.
 * It names no handler, role, caller, data source or model of its own: those are the opened
 * version's and its airlock's, and no key here could set one. The checks that need no stored row
 * are here; what the opened version offers is checked by {@link BuildRules#fitProblems}.
 *
 * @param from the version it is built from: one opened for building, or a published version its
 *     builder built, which stands for the opened version that one follows
 * @param testers who may ask the draft besides its builder, by e-mail, as typed
 */
@With
@JsonIgnoreProperties(ignoreUnknown = true)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
public record BuildFormDTO(
    String airlockId,
    String from,
    String version,
    String description,
    String llm,
    String prompt,
    List<String> tools,
    List<String> testers) {

  /**
   * The three characters PyYAML's YAML 1.1 reads as the end of a line and Java's YAML 1.2 writes as
   * themselves: a next line, a line separator and a paragraph separator. A Python pod refuses a
   * document that holds one; before it did, what followed one in a prompt was read there as lines
   * of the document, and a draft as a version that is none.
   */
  private static final int[] LINE_BREAKS = {0x0085, 0x2028, 0x2029};

  /**
   * The null character: PostgreSQL stores none in a text or a jsonb, so a text holding one would
   * fail its write as an error of the backend's rather than be refused by its field.
   */
  private static final int NUL = 0x0000;

  /** The sentence that refuses the null character, after the name of the field that held it. */
  static final String NUL_REFUSED =
      String.format("holds U+%04X, a character AIsolate does not take: remove it", NUL);

  /**
   * The most characters a description holds, as a note does. It travels in every document of the
   * version and in the discovery every space of the install shares, which one draft must not be
   * able to make too large for the cluster to take.
   */
  public static final int MOST_DESCRIPTION_CHARS = 2000;

  /** The most testers a draft has, its builder among them: bounded for the same discovery. */
  public static final int MOST_TESTERS = 200;

  /** The most characters a tester's e-mail holds: the longest address mail carries (RFC 5321). */
  public static final int MOST_EMAIL_CHARS = 254;

  public BuildFormDTO {
    // Unset strings read "" on the wire, as a developer's version form does.
    airlockId = strip(airlockId);
    from = strip(from);
    version = strip(version);
    // Kept as written: trimming would take a line break at either end away before it is refused.
    description = description == null ? "" : description;
    llm = strip(llm);
    prompt = prompt == null ? "" : prompt;
    tools = copy(tools);
    testers = copy(testers);
  }

  /**
   * One message per problem the form shows on its own, each naming its field.
   *
   * @param maxPromptChars the longest prompt a builder may write, in characters
   */
  public List<String> validate(int maxPromptChars) {
    List<String> errors = new ArrayList<>();
    if (airlockId.isEmpty()) {
      errors.add("airlock_id: required");
    }
    if (from.isEmpty()) {
      errors.add("from: required");
    } else if (from.equals(version)) {
      errors.add("from: a version is not built from itself");
    }
    errors.addAll(VersionFormDTO.nameProblems(version));
    int described = characters(description);
    if (described > MOST_DESCRIPTION_CHARS) {
      errors.add(
          "description: at most " + MOST_DESCRIPTION_CHARS + " characters, not " + described);
    }
    characterProblems(List.of(description), true)
        .forEach(problem -> errors.add("description: " + problem));
    if (llm.isEmpty()) {
      errors.add("llm: pick the model that answers");
    }
    int length = characters(prompt);
    if (length > maxPromptChars) {
      errors.add("prompt: at most " + maxPromptChars + " characters, not " + length);
    }
    characterProblems(List.of(prompt), true).forEach(problem -> errors.add("prompt: " + problem));
    Names.problems("name", tools).forEach(problem -> errors.add("tools: " + problem));
    // A tool's name reaches no document unless the opened version lists it, so the line breaks
    // are no tool's problem; the null character is, before any check reads the name.
    characterProblems(tools, false).forEach(problem -> errors.add("tools: " + problem));
    return errors;
  }

  /**
   * The testers as the row and the draft's document hold them: the builder first, who is always a
   * tester of their own draft, then each e-mail of the form once, its letters {@code A} to {@code
   * Z} lower-cased ({@link Emails#lower}) and nothing else changed or trimmed, so that the list is
   * compared here exactly as admission compares it.
   *
   * @param builder the builder's e-mail, lower-cased the same way
   */
  public List<String> testersWith(String builder) {
    Set<String> once = new LinkedHashSet<>();
    once.add(builder);
    // An absent entry is kept, for testerProblems to refuse by name rather than to drop in silence.
    testers.forEach(tester -> once.add(tester == null ? null : Emails.lower(tester)));
    return Collections.unmodifiableList(new ArrayList<>(once));
  }

  /**
   * What keeps a tester list from being stored, each message naming the field: more testers than a
   * draft may have, which alone is said of a list that long; the null character or one of the three
   * line breaks; an e-mail longer than one may be; and whatever the loader refuses in a draft's
   * document ({@link Names#emailProblems}), so that no list is stored that the loader, or a Python
   * pod, then refuses for as long as the row holds it.
   *
   * @param stored the list as {@link #testersWith} gives it
   */
  public static List<String> testerProblems(List<String> stored) {
    if (stored.size() > MOST_TESTERS) {
      return List.of("testers: at most " + MOST_TESTERS + ", you among them, not " + stored.size());
    }
    List<String> problems = new ArrayList<>(characterProblems(stored, true));
    List<String> fitting = new ArrayList<>();
    for (String tester : stored) {
      int length = tester == null ? 0 : characters(tester);
      if (length > MOST_EMAIL_CHARS) {
        // Said by its length, never repeated back: the answer stays as short as the limit.
        problems.add("an e-mail holds at most " + MOST_EMAIL_CHARS + " characters, not " + length);
      } else {
        fitting.add(tester);
      }
    }
    problems.addAll(Names.emailProblems(fitting));
    return problems.stream().distinct().map(problem -> "testers: " + problem).toList();
  }

  /**
   * What the row stores as the version's definition: the model, the prompt and the tools, and no
   * handler and no model of its own. A form without a prompt takes the one every version without
   * one has, since a document without a prompt is one the loader refuses.
   */
  public VersionFormDTO toDefinition() {
    return new VersionFormDTO(
            version,
            description,
            List.of(),
            List.of(),
            llm,
            prompt,
            tools,
            List.of(),
            List.of(),
            null,
            null)
        .withDefaultPrompt();
  }

  /**
   * One sentence for each refused character the texts hold, in the characters' order: the null
   * character, and with {@code lineBreaks} the three line breaks, which matter only in a text that
   * reaches a document.
   */
  private static List<String> characterProblems(List<String> texts, boolean lineBreaks) {
    int[] refused = lineBreaks ? LINE_BREAKS : new int[0];
    Set<Integer> held = new TreeSet<>();
    for (String text : texts) {
      if (holdsNul(text)) {
        held.add(NUL);
      }
      for (int lineBreak : refused) {
        if (text != null && text.indexOf(lineBreak) >= 0) {
          held.add(lineBreak);
        }
      }
    }
    return held.stream()
        .map(character ->
            character == NUL
                ? NUL_REFUSED
                : String.format(
                    "holds U+%04X, a line break AIsolate does not take: remove it", character))
        .toList();
  }

  /**
   * A text's length as every limit of a builder's is told: in characters. Counted in Java's chars,
   * a text in a script that takes two of them a character would be refused at half the length.
   */
  static int characters(String text) {
    return text.codePointCount(0, text.length());
  }

  /** Whether the text holds the null character, which no text a builder writes may hold. */
  static boolean holdsNul(String text) {
    return text != null && text.indexOf(NUL) >= 0;
  }

  private static String strip(String s) {
    return s == null ? "" : s.strip();
  }

  /** Unlike {@code List.copyOf}, an absent entry is kept: the checks refuse it by its field. */
  private static List<String> copy(List<String> names) {
    return names == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(names));
  }
}
