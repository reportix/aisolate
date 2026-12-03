import { ApiError, Unauthorized, Unreachable } from "@aisolate/ui";
import { describe, expect, it } from "vitest";
import {
  DRAFTS_KEPT_OUT,
  actionsOf,
  actionsOnAirlockPage,
  actionsOnBuildPage,
  canBuildAgain,
  noteErrorsShown,
  noteProblems,
  otherTesters,
  reviewActions,
  rebuildRefusal,
  sentForm,
  settled,
  stateSentence,
  buildProblems,
  formFrom,
  formOf,
  notTakenNotice,
  rebuildFrom,
  splitErrors,
  stateLabel,
  tryItUrl,
  type Action,
} from "../build";
import { NOT_APPLIED } from "../notice";
import type { BuildSpace, BuiltState } from "../types";
import { builtOf, openedOf } from "./airlock.fixture";

/** Who asks, by their e-mail and their role in the space; nora built the version. */
const WHO: Record<string, [string, BuildSpace["caller_role"]]> = {
  its_builder: ["nora@example.com", "builder"],
  another_builder: ["guest@example.com", "builder"],
  a_developer: ["jasmine@example.com", "developer"],
  the_admin: ["andrew@example.com", "admin"],
  its_builder_a_developer: ["nora@example.com", "developer"],
};

describe("stateLabel", () => {
  it.each<[BuiltState, string | null, string]>([
    ["draft", null, "Draft"],
    ["awaiting_approval", null, "Awaiting approval"],
    ["published", null, "Published"],
    ["stopped", null, "Stopped"],
    ["withdrawn", null, "Withdrawn"],
    ["published", "tools: holidays is not a tool v1 offers", "Invalid · Published"],
    ["draft", "llm: gpt is v1's own model", "Invalid · Draft"],
  ])("given_%s_version_with_reason_%s_when_labelled_then_%s", (state, reason, expected) => {
    // Arrange
    const version = { state, invalid_reason: reason };

    // Act
    const label = stateLabel(version);

    // Assert
    expect(label).toBe(expected);
  });
});

describe("actionsOf", () => {
  it.each<[string, string, Action[]]>([
    ["draft", "its_builder", ["edit", "try", "ask", "stop", "withdraw"]],
    // An Invalid version runs nothing: there is nothing to try, as there is nothing to ask for.
    ["invalid_draft", "its_builder", ["edit", "stop", "withdraw"]],
    ["awaiting_approval", "its_builder", ["try", "stop", "withdraw"]],
    ["invalid_awaiting_approval", "its_builder", ["stop", "withdraw"]],
    ["published", "its_builder", ["try", "rebuild", "withdraw"]],
    ["invalid_published", "its_builder", ["rebuild", "withdraw"]],
    ["stopped", "its_builder", ["restart", "withdraw"]],
    ["invalid_stopped", "its_builder", ["restart", "withdraw"]],
    ["withdrawn", "its_builder", []],
    ["invalid_withdrawn", "its_builder", []],
    ["draft", "another_builder", []],
    ["invalid_draft", "another_builder", []],
    ["awaiting_approval", "another_builder", []],
    ["invalid_awaiting_approval", "another_builder", []],
    ["published", "another_builder", []],
    ["invalid_published", "another_builder", []],
    ["stopped", "another_builder", []],
    ["invalid_stopped", "another_builder", []],
    ["withdrawn", "another_builder", []],
    ["invalid_withdrawn", "another_builder", []],
    ["draft", "a_developer", ["withdraw"]],
    ["invalid_draft", "a_developer", ["withdraw"]],
    ["awaiting_approval", "a_developer", ["approve", "refuse", "withdraw"]],
    ["invalid_awaiting_approval", "a_developer", ["refuse", "withdraw"]],
    ["published", "a_developer", ["withdraw"]],
    ["invalid_published", "a_developer", ["withdraw"]],
    ["stopped", "a_developer", ["withdraw"]],
    ["invalid_stopped", "a_developer", ["withdraw"]],
    ["withdrawn", "a_developer", []],
    ["invalid_withdrawn", "a_developer", []],
    ["draft", "the_admin", ["withdraw"]],
    ["invalid_draft", "the_admin", ["withdraw"]],
    ["awaiting_approval", "the_admin", ["approve", "refuse", "withdraw"]],
    ["invalid_awaiting_approval", "the_admin", ["refuse", "withdraw"]],
    ["published", "the_admin", ["withdraw"]],
    ["invalid_published", "the_admin", ["withdraw"]],
    ["stopped", "the_admin", ["withdraw"]],
    ["invalid_stopped", "the_admin", ["withdraw"]],
    ["withdrawn", "the_admin", []],
    ["invalid_withdrawn", "the_admin", []],
    // A developer may publish a version they built themselves (R11): both rows of C3 hold.
    ["draft", "its_builder_a_developer", ["edit", "try", "ask", "stop", "withdraw"]],
    [
      "awaiting_approval",
      "its_builder_a_developer",
      ["try", "stop", "approve", "refuse", "withdraw"],
    ],
    ["invalid_draft", "its_builder_a_developer", ["edit", "stop", "withdraw"]],
    ["invalid_awaiting_approval", "its_builder_a_developer", ["stop", "refuse", "withdraw"]],
    ["published", "its_builder_a_developer", ["try", "rebuild", "withdraw"]],
    ["invalid_published", "its_builder_a_developer", ["rebuild", "withdraw"]],
  ])("given_%s_version_and_%s_when_actions_asked_then_%j", (state, who, expected) => {
    // Arrange
    const invalid = state.startsWith("invalid_");
    const version = builtOf({
      state: state.replace(/^invalid_/, "") as BuiltState,
      invalid_reason: invalid ? "tools: holidays is not a tool v1 offers" : null,
    });
    const [me, role] = WHO[who];

    // Act
    const actions = actionsOf(version, me, role);

    // Assert
    expect(actions).toEqual(expected);
  });

  it("given_builder_email_written_in_another_case_when_actions_asked_then_its_own", () => {
    // Arrange: the backend stores the builder lower-cased; the token may carry capitals
    const version = builtOf({ built_by: "nora@example.com" });

    // Act
    const actions = actionsOf(version, "Nora@Example.COM", "builder");

    // Assert
    expect(actions).toEqual(["edit", "try", "ask", "stop", "withdraw"]);
  });

  it("given_builder_email_with_a_letter_that_only_looks_the_same_when_actions_asked_then_not_its_own", () => {
    // Arrange: only A to Z fold (R5); a dotless ı is never an i
    const version = builtOf({ built_by: "nıra@example.com" });

    // Act
    const actions = actionsOf(version, "nira@example.com", "builder");

    // Assert
    expect(actions).toEqual([]);
  });
});

describe("canBuildAgain", () => {
  it.each([
    ["its_opened_version_still_open", true, [openedOf()]],
    ["its_opened_version_closed_since", false, [openedOf({ version: "v2" })]],
    [
      "a_version_of_that_name_open_in_another_airlock",
      false,
      [openedOf({ airlock_id: "acme-it" })],
    ],
    ["nothing_open", false, []],
  ])("given_published_version_and_%s_when_asked_then_%s", (_, expected, opened) => {
    // Arrange: trial follows v1 of acme-hr
    const published = builtOf({ state: "published", testers: null });

    // Act
    const can = canBuildAgain(published, opened);

    // Assert
    expect(can).toBe(expected);
  });
});

describe("actionsOnBuildPage", () => {
  it.each([
    ["still_open", ["try", "rebuild", "withdraw"], [openedOf()]],
    // R10: the backend refuses a build from it once v1 is closed, so it is not offered.
    ["closed_since", ["try", "withdraw"], []],
  ])(
    "given_published_version_whose_opened_version_is_%s_when_actions_asked_then_%j",
    (_, expected, opened) => {
      // Arrange
      const published = builtOf({ state: "published", testers: null });

      // Act
      const actions = actionsOnBuildPage(published, "nora@example.com", "builder", opened);

      // Assert
      expect(actions).toEqual(expected);
    },
  );
});

/** A built version in `state`, Invalid when it reads `invalid_<state>`. */
const inState = (state: string) =>
  builtOf({
    state: state.replace(/^invalid_/, "") as BuiltState,
    invalid_reason: state.startsWith("invalid_") ? "tools: holidays is not a tool v1 offers" : null,
  });

describe("reviewActions", () => {
  it.each<[string, string, Action[]]>([
    ["awaiting_approval", "a_developer", ["approve", "refuse"]],
    ["awaiting_approval", "the_admin", ["approve", "refuse"]],
    // A request that is Invalid is refused, which returns it to its builder for repair.
    ["invalid_awaiting_approval", "a_developer", ["refuse"]],
    // R11: a developer reviews a request they built themselves.
    ["awaiting_approval", "its_builder_a_developer", ["approve", "refuse"]],
    ["awaiting_approval", "its_builder", []],
    ["draft", "a_developer", []],
    ["published", "a_developer", []],
  ])("given_%s_version_and_%s_when_its_review_asked_then_%j", (state, who, expected) => {
    // Arrange
    const version = inState(state);
    const [me, role] = WHO[who];

    // Act
    const actions = reviewActions(version, me, role);

    // Assert
    expect(actions).toEqual(expected);
  });
});

describe("actionsOnAirlockPage", () => {
  it.each<[string, string, Action[]]>([
    ["draft", "a_developer", ["withdraw"]],
    ["awaiting_approval", "a_developer", ["approve", "refuse", "withdraw"]],
    ["invalid_awaiting_approval", "a_developer", ["refuse", "withdraw"]],
    ["published", "the_admin", ["withdraw"]],
    ["stopped", "a_developer", ["withdraw"]],
    ["withdrawn", "a_developer", []],
    // Its builder's own steps are the Build page's, a developer's own version included.
    ["draft", "its_builder_a_developer", ["withdraw"]],
    ["published", "its_builder_a_developer", ["withdraw"]],
  ])("given_%s_version_and_%s_when_actions_asked_then_%j", (state, who, expected) => {
    // Arrange
    const version = inState(state);
    const [me, role] = WHO[who];

    // Act
    const actions = actionsOnAirlockPage(version, me, role);

    // Assert
    expect(actions).toEqual(expected);
  });
});

describe("noteProblems", () => {
  it.each<[string, string, boolean, string[]]>([
    ["a_refusal_without_a_note", "", true, ["note: required"]],
    // The backend reads a blank note as none.
    ["a_refusal_with_a_blank_note", "  \n ", true, ["note: required"]],
    ["a_refusal_with_a_note", "Say which contract you read.", true, []],
    // Blank as Java's isBlank reads it: no-break spaces are text, the unit separator is space.
    ["a_refusal_with_no_break_spaces_alone", "\u00a0\u2007\u202f", true, []],
    ["a_refusal_with_separators_alone", "\u001c\u001f\u2028\u3000\v", true, ["note: required"]],
    ["a_request_without_a_note", "", false, []],
    // Counted in characters as the backend counts it: 4000 UTF-16 units, 2000 characters.
    ["a_note_of_2000_characters_outside_the_basic_plane", "𝔸".repeat(2000), true, []],
    [
      "a_note_of_2001_characters",
      "a".repeat(2001),
      true,
      ["note: at most 2000 characters, not 2001"],
    ],
  ])("given_%s_when_checked_then_its_problems", (_, note, required, expected) => {
    // Arrange / Act
    const problems = noteProblems(note, required);

    // Assert
    expect(problems).toEqual(expected);
  });
});

describe("noteErrorsShown", () => {
  it.each<[string, string[], string, boolean, string[]]>([
    // Every refusal starts with an empty note: it keeps Refuse waiting and is no error yet.
    ["an_empty_refusal_note_as_it_starts", [], "", true, []],
    [
      "a_note_too_long_as_it_is_typed",
      [],
      "a".repeat(2001),
      false,
      ["note: at most 2000 characters, not 2001"],
    ],
    // What the backend refused shows under the note, whatever the UI thought of it.
    ["a_note_the_backend_refused_as_none", ["note: required"], "\u001f", true, ["note: required"]],
  ])("given_%s_when_shown_then_its_errors", (_, refused, note, required, expected) => {
    // Arrange / Act
    const shown = noteErrorsShown(refused, note, required);

    // Assert
    expect(shown).toEqual(expected);
  });
});

describe("rebuildRefusal", () => {
  it.each([
    ["its_builders_published_version_whose_opened_version_is_open", {}, [openedOf()], null],
    [
      "its_builders_published_version_whose_opened_version_was_closed",
      {},
      [],
      "v1, which trial follows, is not opened for building any more",
    ],
    // Reached by its address: what the backend refuses, in its words, before the editor is filled.
    [
      "another_builders_published_version",
      { built_by: "guest@example.com" },
      [openedOf()],
      "trial is not a version of acme-hr opened for building",
    ],
    [
      "its_builders_draft",
      { state: "draft" as const },
      [openedOf()],
      "trial is not a version of acme-hr opened for building",
    ],
  ])("given_%s_when_built_from_then_why_not", (_, over, opened, expected) => {
    // Arrange
    const version = builtOf({ state: "published", testers: null, ...over });

    // Act
    const refusal = rebuildRefusal(version, "nora@example.com", opened);

    // Assert
    expect(refusal).toBe(expected);
  });
});

describe("formFrom", () => {
  it("given_opened_version_whose_model_is_its_own_when_form_made_then_no_model_picked", () => {
    // Arrange: the backend sends "" for a model the opened version defines itself
    const opened = openedOf({ llm: "" });

    // Act
    const form = formFrom(opened, "nora@example.com");

    // Assert
    expect(form).toEqual({
      airlock_id: "acme-hr",
      from: "v1",
      version: "",
      description: "",
      llm: "",
      prompt: "Answer from the contracts alone.",
      tools: ["contracts", "holidays"],
      testers: ["nora@example.com"],
    });
  });

  it("given_opened_version_with_a_model_offered_when_form_made_then_that_model_picked", () => {
    // Arrange
    const opened = openedOf({ llm: "gpt" });

    // Act
    const form = formFrom(opened, "nora@example.com");

    // Assert
    expect(form.llm).toBe("gpt");
  });

  it("given_published_version_when_built_again_then_its_choices_and_its_name_as_from", () => {
    // Arrange
    const published = builtOf({
      state: "published",
      testers: null,
      llm: "gpt",
      prompt: "Answer in one line.",
      tools: ["holidays"],
    });

    // Act
    const form = rebuildFrom(published, "nora@example.com");

    // Assert
    expect(form).toEqual({
      airlock_id: "acme-hr",
      from: "trial",
      version: "",
      description: "",
      llm: "gpt",
      prompt: "Answer in one line.",
      tools: ["holidays"],
      testers: ["nora@example.com"],
    });
  });
});

describe("formOf", () => {
  it.each([
    ["draft", ["nora@example.com", "eric@example.com"], ["nora@example.com", "eric@example.com"]],
    // Published, it has no testers: its builder stands for them, as the backend would add them.
    ["published", null, ["nora@example.com"]],
  ] as const)(
    "given_%s_version_when_its_form_read_then_what_it_holds",
    (state, testers, expected) => {
      // Arrange
      const version = builtOf({ state, testers: testers && [...testers], description: "Briefer" });

      // Act
      const form = formOf(version);

      // Assert
      expect(form).toEqual({
        airlock_id: "acme-hr",
        from: "v1",
        version: "trial",
        description: "Briefer",
        llm: "granite",
        prompt: "Answer from the contracts alone, briefly.",
        tools: ["contracts"],
        testers: expected,
      });
    },
  );
});

describe("splitErrors", () => {
  it("given_a_refused_save_when_split_then_the_fields_to_the_editor_and_the_rest_to_the_banner", () => {
    // Arrange
    const errors = [
      "version: the name trial is taken",
      "prompt: at most 8000 characters, not 8001",
      "state: you run 3 drafts in this space, the most a builder may (platform.builder.maxDrafts)",
      "from: v1 is not a version of acme-hr opened for building",
    ];

    // Act
    const split = splitErrors(errors);

    // Assert: the backend's version is the editor's name
    expect(split).toEqual({
      fields: ["name: the name trial is taken", "prompt: at most 8000 characters, not 8001"],
      banner:
        "you run 3 drafts in this space, the most a builder may (platform.builder.maxDrafts) v1 is not a version of acme-hr opened for building",
    });
  });

  it.each([
    // The backend's one refusal of a build that names no field.
    ["your token carries no e-mail", "your token carries no e-mail"],
    // Without a colon nothing is a field, even what ends one character after a field's name.
    ["tools.", "tools."],
  ])("given_an_error_without_a_colon_%s_when_split_then_to_the_banner", (error, banner) => {
    // Arrange / Act
    const split = splitErrors([error]);

    // Assert
    expect(split).toEqual({ fields: [], banner });
  });

  it("given_a_refused_review_when_split_by_its_note_then_the_note_under_it_and_the_rest_to_the_banner", () => {
    // Arrange: a refusal's one field is its note; a state or a limit names none
    const errors = [
      "note: required",
      "state: this airlock has 20 published built versions, the most it may (platform.builder.maxPublished)",
    ];

    // Act
    const split = splitErrors(errors, { note: "Note" });

    // Assert
    expect(split).toEqual({
      fields: ["note: required"],
      banner:
        "this airlock has 20 published built versions, the most it may (platform.builder.maxPublished)",
    });
  });

  it("given_errors_of_fields_alone_when_split_then_no_banner", () => {
    // Arrange / Act
    const split = splitErrors(["llm: pick the model that answers"]);

    // Assert
    expect(split).toEqual({ fields: ["llm: pick the model that answers"], banner: null });
  });
});

describe("sentForm", () => {
  const draft = (others: string) => ({
    ...formFrom(openedOf(), "nora@example.com"),
    version: "  trial ",
    description: " Briefer\n",
    prompt: "  Answer briefly.\n",
    others,
  });

  it.each([
    ["the_others_alone", "eric@example.com\nivy@example.com"],
    // Typed again, in another case, between blank lines: still sent once, first.
    ["the_builder_typed_again", "\n Nora@Example.com \neric@example.com\n\n  ivy@example.com  \n"],
  ])("given_testers_with_%s_when_sent_then_the_builder_first_and_once", (_, others) => {
    // Arrange
    const typed = draft(others);

    // Act
    const form = sentForm(typed, "nora@example.com");

    // Assert: the name and description trimmed, the prompt as written
    expect(form).toEqual({
      airlock_id: "acme-hr",
      from: "v1",
      version: "trial",
      description: "Briefer",
      llm: "granite",
      prompt: "  Answer briefly.\n",
      tools: ["contracts", "holidays"],
      testers: ["nora@example.com", "eric@example.com", "ivy@example.com"],
    });
  });

  it("given_no_builder_email_when_sent_then_the_lines_alone", () => {
    // Arrange: a token without an e-mail, which the backend refuses by name
    const typed = draft("eric@example.com");

    // Act
    const form = sentForm(typed, "");

    // Assert
    expect(form.testers).toEqual(["eric@example.com"]);
  });

  it("given_stored_testers_when_shown_then_the_others_one_a_line_without_the_builder", () => {
    // Arrange / Act
    const text = otherTesters(
      ["nora@example.com", "eric@example.com", "ivy@example.com"],
      "Nora@example.com",
    );

    // Assert
    expect(text).toBe("eric@example.com\nivy@example.com");
  });
});

describe("stateSentence", () => {
  const CLOSED =
    "It is published, so it cannot be edited, and no new draft can be built from it: v1, which it follows, is not opened for building any more.";
  // Without the space's opened versions, what is true whether v1 is open or not.
  const UNREAD =
    "It is published, so it cannot be edited: only its builder builds a new draft from it, and only while v1 is opened for building.";

  it.each<[BuiltState, string, "v1_open" | "v1_closed" | "opened_versions_unread", string]>([
    ["draft", "its_builder", "v1_open", "It is a draft, and only its builder edits it."],
    ["draft", "a_developer", "v1_open", "It is a draft, and only its builder edits it."],
    [
      "awaiting_approval",
      "its_builder",
      "v1_open",
      "It awaits approval, so it cannot be edited: stopping it and restarting it makes it a draft again.",
    ],
    // Stopping and restarting are its builder's steps alone: a reviewer is told what they can do.
    [
      "awaiting_approval",
      "a_developer",
      "v1_open",
      "It awaits approval, so it cannot be edited: a refusal returns it to its builder as a draft.",
    ],
    [
      "awaiting_approval",
      "the_admin",
      "v1_open",
      "It awaits approval, so it cannot be edited: a refusal returns it to its builder as a draft.",
    ],
    [
      "published",
      "its_builder",
      "v1_open",
      "It is published, so it cannot be edited: a change is a new draft built from it.",
    ],
    // R10: once v1 is closed the backend refuses a new draft from it, to its builder as to anyone.
    ["published", "its_builder", "v1_closed", CLOSED],
    ["published", "a_developer", "v1_closed", CLOSED],
    ["published", "its_builder", "opened_versions_unread", UNREAD],
    ["published", "a_developer", "opened_versions_unread", UNREAD],
    [
      "published",
      "a_developer",
      "v1_open",
      "It is published, so it cannot be edited: only its builder builds a new draft from it.",
    ],
    [
      "published",
      "its_builder_a_developer",
      "v1_open",
      "It is published, so it cannot be edited: a change is a new draft built from it.",
    ],
    [
      "stopped",
      "its_builder",
      "v1_open",
      "It is stopped, so it cannot be edited: restarting it makes it a draft again.",
    ],
    [
      "stopped",
      "a_developer",
      "v1_open",
      "It is stopped, so it cannot be edited: only its builder restarts it.",
    ],
    ["withdrawn", "its_builder", "v1_open", "It is withdrawn, for good, and kept for the record."],
    ["withdrawn", "a_developer", "v1_open", "It is withdrawn, for good, and kept for the record."],
  ])(
    "given_%s_version_read_by_%s_with_%s_when_said_then_a_sentence_true_for_them",
    (state, who, open, expected) => {
      // Arrange
      const version = builtOf({
        state,
        testers: state === "published" ? null : ["nora@example.com"],
      });
      const opened = { v1_open: [openedOf()], v1_closed: [], opened_versions_unread: null }[open];

      // Act
      const sentence = stateSentence(version, WHO[who][0], opened);

      // Assert
      expect(sentence).toBe(expected);
    },
  );
});

describe("settled", () => {
  it("given_a_load_that_answers_when_settled_then_its_data", async () => {
    // Arrange / Act
    const part = await settled(Promise.resolve([1, 2]), "Could not load acme");

    // Assert
    expect(part).toEqual({ data: [1, 2] });
  });

  it("given_a_load_refused_when_settled_then_why_not_and_the_others_stand", async () => {
    // Arrange
    const refused = Promise.reject(new ApiError(404, "unknown space"));

    // Act
    const part = await settled(refused, "Could not load acme");

    // Assert
    expect(part).toEqual({ failed: "unknown space" });
  });

  // onApiError takes it from the page's load: a 401 restarts the sign-in, no backend takes the UI over.
  it.each([
    ["whose_sign_in_ran_out", new Unauthorized()],
    ["that_reaches_no_backend", new Unreachable("server")],
  ])("given_a_load_%s_when_settled_then_the_page_fails_as_every_page_does", async (_, failure) => {
    // Arrange
    const failed = Promise.reject(failure);

    // Act / Assert
    await expect(settled(failed, "Could not load acme")).rejects.toBe(failure);
  });
});

describe("tryItUrl", () => {
  it("given_no_chat_url_when_try_it_asked_then_null", () => {
    // Arrange
    const version = builtOf();

    // Act
    const url = tryItUrl(undefined, version);

    // Assert
    expect(url).toBeNull();
  });

  it("given_chat_url_when_try_it_asked_then_airlock_and_version_in_the_query", () => {
    // Arrange
    const version = builtOf({ airlock_id: "acme-hr", version: "trial" });

    // Act
    const url = tryItUrl("https://chat.example.com", version);

    // Assert
    expect(url).toBe("https://chat.example.com/?airlock=acme-hr&version=trial");
  });

  it("given_chat_url_and_names_to_encode_when_try_it_asked_then_both_values_url_encoded", () => {
    // Arrange: the names never hold these today; a value is still never read as two
    const version = builtOf({ airlock_id: "a&b", version: "c d" });

    // Act
    const url = tryItUrl("https://chat.example.com/", version);

    // Assert
    expect(url).toBe("https://chat.example.com/?airlock=a%26b&version=c+d");
  });
});

describe("buildProblems", () => {
  const form = () => ({ ...formFrom(openedOf(), "nora@example.com"), version: "trial" });
  /** That many testers as the editor sends them, the builder first. */
  const testers = (count: number) => [
    "nora@example.com",
    ...Array.from({ length: count - 1 }, (_, i) => `tester-${i + 1}@example.com`),
  ];

  it.each([
    ["fits", {}, false, []],
    ["without_a_name", { version: "" }, false, ["name: required"]],
    ["with_a_fixed_name_it_does_not_check", { version: "" }, true, []],
    ["without_a_model", { llm: "" }, false, ["llm: pick the model that answers"]],
    [
      "with_a_prompt_over_the_limit",
      { prompt: "a".repeat(8001) },
      false,
      ["prompt: at most 8000 characters, not 8001"],
    ],
    // Counted in code points, as the backend counts: 8000 of them are 16000 UTF-16 units here.
    ["with_a_prompt_at_the_limit_in_another_script", { prompt: "𝔸".repeat(8000) }, false, []],
    [
      "with_a_tester_who_is_no_email",
      { testers: ["nora@example.com", "eric"] },
      false,
      ["testers: eric is no e-mail"],
    ],
    // As a note: counted in code points, refused one character past the limit.
    [
      "with_a_description_over_the_limit",
      { description: "a".repeat(2001) },
      false,
      ["description: at most 2000 characters, not 2001"],
    ],
    [
      "with_a_description_at_the_limit_in_another_script",
      { description: "𝔸".repeat(2000) },
      false,
      [],
    ],
    // The builder is one of the 200.
    ["with_the_most_testers", { testers: testers(200) }, false, []],
    [
      "with_one_tester_more",
      { testers: testers(201) },
      false,
      ["testers: at most 200, you among them, not 201"],
    ],
    // Counted as the backend stores them: once each, the letters A to Z without case.
    [
      "with_the_most_testers_and_one_typed_again_in_capitals",
      { testers: [...testers(200), "TESTER-1@EXAMPLE.COM"] },
      false,
      [],
    ],
  ])("given_build_form_%s_when_checked_then_its_problems", (_, over, nameFixed, expected) => {
    // Arrange
    const checked = { ...form(), ...over };

    // Act
    const problems = buildProblems(checked, 8000, nameFixed);

    // Assert
    expect(problems).toEqual(expected);
  });
});

describe("notTakenNotice", () => {
  it.each([
    ["definition-drops-draft", DRAFTS_KEPT_OUT],
    [null, NOT_APPLIED],
    ["another-word", NOT_APPLIED],
  ])("given_cluster_reason_%s_when_a_write_was_not_taken_then_its_sentence", (reason, expected) => {
    // Arrange / Act
    const notice = notTakenNotice(reason);

    // Assert
    expect(notice).toBe(expected);
  });

  // The reason is the space's, not one write's: whoever wrote reads it, a developer, a reviewer or
  // a builder who stopped a draft, so it asks nobody to save again and promises no retry that
  // mends nothing.
  it("given_the_spaces_drafts_kept_out_when_said_then_a_sentence_true_for_whoever_wrote", () => {
    // Arrange / Act / Assert: the words every writer reads, verbatim
    expect(DRAFTS_KEPT_OUT).toBe(
      "Saved. This space's drafts are kept out of the cluster: its definition of AirlockVersion is older than this AIsolate and would open them to everyone their airlock admits. They stay out until the admin applies this release's definitions.",
    );
    expect(DRAFTS_KEPT_OUT).not.toMatch(/save again|five minutes|this draft/);
  });
});
