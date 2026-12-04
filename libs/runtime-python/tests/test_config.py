import dataclasses
import json
import re
from pathlib import Path
from typing import Any

import pytest

from aisolate import Stage
from aisolate_runtime import config
from aisolate_runtime.config import ConfigurationError

RENDERED = json.loads((Path(__file__).parent / "fixtures" / "rendered-documents.json").read_text())
AIRLOCK_FILE = "Airlock-hr-assistant.yaml"
VERSION_FILE = "AirlockVersion-hr-assistant-v1.yaml"


def _write(directory: Path, files: dict[str, str]) -> Path:
    directory.mkdir(parents=True, exist_ok=True)
    for name, text in files.items():
        (directory / name).write_text(text)
    return directory


def _with(file: str, change: Any) -> dict[str, str]:
    files = dict(RENDERED["releases"][0]["files"])
    files[file] = change(files[file])
    return files


@pytest.mark.parametrize("release", RENDERED["releases"], ids=[r["revision"] for r in RENDERED["releases"]])
def test_given_controller_rendered_files_when_loaded_then_revision_is_the_one_java_rendered(tmp_path: Path, release: dict[str, Any]) -> None:
    # Arrange: four kinds; Java sorts them as strings, Airlock before AirlockVersion. The last two
    # releases hold a draft: Java's canonical form, and so its revision, carries spec.draft
    directory = _write(tmp_path / "config", release["files"])

    # Act
    configuration = config.load(directory, release["revision"])

    # Assert
    assert configuration.revision == release["revision"]


@pytest.mark.parametrize("release", RENDERED["releases"], ids=[r["revision"] for r in RENDERED["releases"]])
def test_given_controller_rendered_files_when_loaded_then_testers_are_the_ones_java_read(
        tmp_path: Path, release: dict[str, Any]) -> None:
    # Arrange: a release without testers holds no draft
    directory = _write(tmp_path / "config", release["files"])
    expected = tuple(release["testers"]) if "testers" in release else None

    # Act
    [version] = config.load(directory, release["revision"]).versions.values()

    # Assert: none and no testers are told apart, as a version that is no draft and a draft nobody can ask
    assert version.testers == expected
    assert (version.testers is None) == (expected is None)


def test_given_rendered_files_when_loaded_then_version_resolved_from_its_airlock_and_space(tmp_path: Path) -> None:
    # Arrange
    directory = _write(tmp_path / "config", RENDERED["releases"][0]["files"])

    # Act
    configuration = config.load(directory, None)
    version = configuration.version("hr-assistant", "v1")

    # Assert
    assert list(configuration.versions) == ["hr-assistant-v1"] and configuration.version("hr-assistant", "v2") is None
    assert (version.space, version.airlock, version.label, version.name) == ("hr-acme", "hr-assistant", "v1", "hr-assistant-v1")
    assert version.tools == ("read_records", "aggregate_records")
    assert version.handlers[Stage.CONTEXT_PREPARATOR] == ("HrDocumentsContextPreparator",)
    assert version.handlers[Stage.ANSWER_VERIFIER] == ("SalaryVerifier",)
    assert version.code.language == "java" and version.code.digest.startswith("sha256:")
    assert (version.llm, [llm.id for llm in version.llms]) == ("granite", ["granite", "nomic", "qwen"])
    assert version.access.roles == ("ceo", "hr", "employee") and version.access.callers == ("*",) and version.access.clients == ()
    assert [ds.id for ds in version.data_sources] == ["acme_hr", "audit_log", "hr-documents"]


def test_given_other_revision_when_loaded_then_mismatch_refused(tmp_path: Path) -> None:
    # Arrange
    directory = _write(tmp_path / "config", RENDERED["releases"][0]["files"])

    # Act / Assert
    with pytest.raises(ConfigurationError, match=f"revision mismatch: AISOLATE_CONFIG_REVISION says 000000000000, the documents hash to {RENDERED['releases'][0]['revision']}"):
        config.load(directory, "000000000000")


@pytest.mark.parametrize(
    ("file", "change", "problem"),
    [
        (VERSION_FILE, lambda t: t.replace("  airlock: hr-assistant\n", "  airlock: hr-assistant\n  airlok: x\n", 1), "spec.airlok: unknown field"),
        (VERSION_FILE, lambda t: t.replace("  airlock: hr-assistant\n", "  airlock: hr-assistant\n  airlock: other\n", 1), "duplicate key airlock"),
        (VERSION_FILE, lambda t: t.replace("  airlock: hr-assistant\n", "  airlock: nowhere\n", 1), "spec.airlock nowhere is no Airlock"),
        (VERSION_FILE, lambda t: t.replace("  version: v1\n", "  version: v2\n", 1), "metadata.name must be hr-assistant-v2"),
        (VERSION_FILE, lambda t: t.replace("kind: AirlockVersion", "kind: Pipeline"), "unknown kind Pipeline"),
        (VERSION_FILE, lambda t: t.replace("aisolate.dev/v1", "aisolate.dev/v2"), "apiVersion aisolate.dev/v2 is not aisolate.dev/v1"),
        (VERSION_FILE, lambda t: "".join(t.rsplit("    - aggregate_records\n", 1)), "spec.tools aggregate_records not in the code"),
        (VERSION_FILE, lambda t: t.replace("  llm: granite\n", "  llm: gemma\n"), "llm gemma is no model of it, of Airlock hr-assistant, of Space hr-acme or of AIsolate"),
        (VERSION_FILE, lambda t: t.replace("  llm: granite\n", ""), "AirlockVersion hr-assistant-v1: spec.llm is required"),
        (VERSION_FILE, lambda t: t.replace("  prompt: |\n    You are the Acme HR assistant. All amounts are in EUR.\n", ""), "AirlockVersion hr-assistant-v1: spec.prompt is required"),
        # A data source needs a login: a version holds none
        (VERSION_FILE, lambda t: t.replace("  llms: []\n", "  dataSources: []\n"), "spec.dataSources: unknown field"),
        # Java's name rule, a chat version's as a gateway's: a handler listed twice would run twice
        (VERSION_FILE, lambda t: t.replace("      - SalaryVerifier\n", "      - SalaryVerifier\n      - SalaryVerifier\n"), "spec.postLLM.answerVerifier.handlers lists SalaryVerifier twice"),
        (AIRLOCK_FILE, lambda t: t.replace("  space: hr-acme\n", "  space: nowhere\n", 1), "spec.space nowhere is no Space"),
        # What runs is the version's
        (AIRLOCK_FILE, lambda t: t.replace("  space: hr-acme\n", "  space: hr-acme\n  llm: granite\n", 1), "Airlock hr-assistant: spec.llm: unknown field"),
    ],
)
def test_given_broken_document_when_loaded_then_refused_naming_it(tmp_path: Path, file: str, change: Any, problem: str) -> None:
    # Arrange
    directory = _write(tmp_path / "config", _with(file, change))

    # Act / Assert
    with pytest.raises(ConfigurationError, match=problem):
        config.load(directory, None)


@pytest.mark.parametrize("blank", [None, "", "  "])
def test_given_no_directory_when_loaded_then_refused(blank: str | None) -> None:
    # Arrange / Act / Assert
    with pytest.raises(ConfigurationError, match="AISOLATE_CONFIG_DIR is required"):
        config.load(blank, None)


def test_given_python_code_when_loaded_then_language_read(tmp_path: Path) -> None:
    # Arrange
    files = _with(VERSION_FILE, lambda t: t.replace("  jar:\n", "  jar:\n    language: python\n"))

    # Act
    version = config.load(_write(tmp_path / "c", files), None).version("hr-assistant", "v1")

    # Assert
    assert version.code.language == "python"


def test_given_airlock_without_versions_when_loaded_then_valid_and_nothing_served(tmp_path: Path) -> None:
    # Arrange: the AIsolate UI creates an airlock before its first deploy
    files = dict(RENDERED["releases"][0]["files"])
    del files[VERSION_FILE]

    # Act
    configuration = config.load(_write(tmp_path / "c", files), None)

    # Assert
    assert configuration.version("hr-assistant", "v1") is None and configuration.versions == {}


def test_given_a_date_like_version_as_java_renders_it_when_loaded_then_read_as_text(tmp_path: Path) -> None:
    # Arrange: Java writes 2026-10-26 unquoted; YAML 1.1 would read a date
    files = _with(VERSION_FILE, lambda t: t.replace("  name: hr-assistant-v1\n", "  name: hr-assistant-2026-10-26\n")
                  .replace("  version: v1\n", "  version: 2026-10-26\n"))

    # Act
    version = config.load(_write(tmp_path / "c", files), None).version("hr-assistant", "2026-10-26")

    # Assert
    assert version.name == "hr-assistant-2026-10-26"


def _with_draft(draft: str) -> dict[str, str]:
    """The first release with ``draft``, as YAML, added to hr-assistant-v1's spec."""
    return _with(VERSION_FILE, lambda t: t.replace("  version: v1\n", f"  version: v1\n  {draft}\n", 1))


def _draft_problems(*problems: str) -> list[str]:
    return [f"{VERSION_FILE}: AirlockVersion hr-assistant-v1: {problem}" for problem in problems]


def test_given_draft_when_loaded_then_version_carries_testers(tmp_path: Path) -> None:
    # Arrange
    files = _with_draft("draft: {testers: [eric@example.com, nora@example.com]}")

    # Act
    version = config.load(_write(tmp_path / "c", files), None).version("hr-assistant", "v1")

    # Assert: in the document's order
    assert version.testers == ("eric@example.com", "nora@example.com")


def test_given_version_when_made_without_testers_then_refused() -> None:
    # Arrange: a default would read a forgotten list as a version that is no draft, open to everyone its airlock admits
    [testers] = [field for field in dataclasses.fields(config.Version) if field.name == "testers"]

    # Act / Assert
    assert testers.default is dataclasses.MISSING and testers.default_factory is dataclasses.MISSING


def test_given_version_without_draft_when_loaded_then_no_testers(tmp_path: Path) -> None:
    # Arrange
    directory = _write(tmp_path / "c", RENDERED["releases"][0]["files"])

    # Act
    version = config.load(directory, None).version("hr-assistant", "v1")

    # Assert
    assert version.testers is None


@pytest.mark.parametrize(
    "draft",
    ["draft: {}", "draft:", "draft: null", "draft: ~", "draft: {testers: }", "draft: {testers: null}", "draft: {testers: ~}"],
)
def test_given_draft_without_testers_when_loaded_then_refused(tmp_path: Path, draft: str) -> None:
    # Arrange: read as a version that is no draft, it would answer everyone its airlock admits
    directory = _write(tmp_path / "c", _with_draft(draft))

    # Act
    with pytest.raises(ConfigurationError) as refused:
        config.load(directory, None)

    # Assert
    assert refused.value.problems == _draft_problems("spec.draft.testers is required")


def test_given_draft_with_empty_testers_when_loaded_then_empty_tuple_not_none(tmp_path: Path) -> None:
    # Arrange: a draft nobody can ask, never a version that is no draft
    files = _with_draft("draft: {testers: []}")

    # Act
    version = config.load(_write(tmp_path / "c", files), None).version("hr-assistant", "v1")

    # Assert
    assert version.testers == () and version.testers is not None


@pytest.mark.parametrize(
    ("draft", "problem"),
    [
        # The empty values a lenient reader would take for no draft
        ("draft: []", "AirlockVersion hr-assistant-v1: spec.draft must be an object"),
        ('draft: ""', "AirlockVersion hr-assistant-v1: spec.draft must be an object"),
        ("draft: false", "AirlockVersion hr-assistant-v1: spec.draft must be an object"),
        ("draft: 0", "AirlockVersion hr-assistant-v1: spec.draft must be an object"),
        ("draft: eric@example.com", "AirlockVersion hr-assistant-v1: spec.draft must be an object"),
        ("draft: {testers: eric@example.com}", "AirlockVersion hr-assistant-v1: spec.draft.testers must be a list"),
        ("draft: {testers: {eric@example.com: true}}", "AirlockVersion hr-assistant-v1: spec.draft.testers must be a list"),
        ("draft: {testers: [7]}", "AirlockVersion hr-assistant-v1: spec.draft.testers[0] must be a string"),
        ("draft: {testers: [[eric@example.com]]}", "AirlockVersion hr-assistant-v1: spec.draft.testers[0] must be a string"),
        ("draft: {testers: [eric@example.com], roles: [ceo]}", "AirlockVersion hr-assistant-v1: spec.draft.roles: unknown field"),
        ("draft: {Testers: [eric@example.com]}", "AirlockVersion hr-assistant-v1: spec.draft.Testers: unknown field"),
        ("Draft: {testers: [eric@example.com]}", "AirlockVersion hr-assistant-v1: spec.Draft: unknown field"),
        ("draft: {testers: [eric@example.com]}\n  draft: {testers: [nora@example.com]}", "duplicate key draft"),
    ],
)
def test_given_draft_of_another_shape_when_loaded_then_refused_naming_it(tmp_path: Path, draft: str, problem: str) -> None:
    # Arrange: each of these Java refuses too, in its parser's words
    directory = _write(tmp_path / "c", _with_draft(draft))

    # Act
    with pytest.raises(ConfigurationError) as refused:
        config.load(directory, None)

    # Assert
    assert refused.value.problems == [f"{VERSION_FILE}: {problem}"]


@pytest.mark.parametrize(
    ("testers", "problems"),
    [
        ("[eric]", ["eric is no e-mail"]),
        ("['']", ["must not contain a blank e-mail"]),
        ("[' ']", ["must not contain a blank e-mail"]),
        ("[null]", ["must not contain a blank e-mail"]),
        ("[eric@example.com, null]", ["must not contain a blank e-mail"]),
        ("[eric@example.com, ERIC@example.com]", ["lists eric@example.com twice"]),
        ("['eric smith@example.com']", ['"eric smith@example.com" has a space in it']),
        ("[eric, '*', eric]", ["lists eric twice", "eric is no e-mail", "* is no e-mail"]),
    ],
)
def test_given_draft_with_unusable_tester_when_loaded_then_refused_as_java_refuses_it(
        tmp_path: Path, testers: str, problems: list[str]) -> None:
    # Arrange: a blank tester above all, which the token with an empty e-mail would be
    directory = _write(tmp_path / "c", _with_draft(f"draft: {{testers: {testers}}}"))

    # Act
    with pytest.raises(ConfigurationError) as refused:
        config.load(directory, None)

    # Assert
    assert refused.value.problems == _draft_problems(*(f"spec.draft.testers {problem}" for problem in problems))


@pytest.mark.parametrize(
    "testers",
    [("jos\u00e9@example.com", "jos\u00c9@example.com"), ("erik@example.com", "eri\u212a@example.com"), ("Eric@Example.com",)],
    ids=["two that differ in a capital with an accent", "two that differ in the Kelvin sign for a k", "one in capitals"],
)
def test_given_testers_admission_tells_apart_when_loaded_then_each_kept_as_written(
        tmp_path: Path, testers: tuple[str, ...]) -> None:
    # Arrange: a list admission reads as two testers must load as two, in both languages; JSON
    # escapes the letters outside ASCII, and a JSON list is a YAML one
    files = _with_draft(f"draft: {{testers: {json.dumps(list(testers))}}}")

    # Act
    version = config.load(_write(tmp_path / "c", files), None).version("hr-assistant", "v1")

    # Assert: folded when compared, never when read
    assert version.testers == testers


DRAFT = next(release for release in RENDERED["releases"] if release.get("testers"))
PROMPT = "    You are the Acme HR assistant. All amounts are in EUR.\n"
NO_DRAFT = ("  tools:", "  - read_records", "  jar:", "    digest: sha256:" + "0" * 64, "    tools:",
            "    - read_records", "--- |")
# Where the character stands, as what the canonical file holds and what it holds instead. In the
# first the prompt goes on, to a reader that ends a line at the character, as the rest of a version
# that is no draft, and its last line opens a second document, text, that takes every line after
# it: the tools, the jar and the draft.
LINE_BREAK_PLACES = {
    "a prompt that ends the document before its draft": lambda line_break: (
        PROMPT, "    You are the Acme HR assistant." + line_break + line_break.join(NO_DRAFT) + "\n"),
    "the end of a prompt's line": lambda line_break: (PROMPT, PROMPT[:-1] + line_break + "\n"),
    "the end of a tester": lambda line_break: ("    - nora@example.com\n", f"    - nora@example.com{line_break}\n"),
}


@pytest.mark.parametrize("line_break", ["\u0085", "\u2028", "\u2029"],
                         ids=["next line", "line separator", "paragraph separator"])
@pytest.mark.parametrize("place", LINE_BREAK_PLACES.values(), ids=LINE_BREAK_PLACES.keys())
def test_given_line_break_java_reads_as_a_character_when_loaded_then_refused_naming_it(
        tmp_path: Path, place: Any, line_break: str) -> None:
    # Arrange: a draft as Java's canonical form writes it, the character raw (taken by running it).
    # YAML 1.1 ends a line at it and Java's YAML 1.2 does not, so this reader would read another
    # document than the one written: other testers, or no draft at all, which answers everyone its
    # airlock admits. The revision, a hash of the file's bytes, cannot tell.
    files = dict(DRAFT["files"])
    canonical, written = place(line_break)
    assert canonical in files[VERSION_FILE]
    version_file = files.pop(VERSION_FILE).replace(canonical, written, 1)
    directory = _write(tmp_path / "c", files)
    (directory / VERSION_FILE).write_bytes(version_file.encode())

    # Act
    with pytest.raises(ConfigurationError) as refused:
        config.load(directory, None)

    # Assert
    assert refused.value.problems == [
        f"{VERSION_FILE}: unacceptable character #x{ord(line_break):04x}: "
        "a line break to this reader, none to the controller that wrote the file"]


@pytest.mark.parametrize(("escape", "character"), [("\\N", "\u0085"), ("\\L", "\u2028"), ("\\P", "\u2029")])
def test_given_the_same_line_break_escaped_when_loaded_then_read_as_the_character(
        tmp_path: Path, escape: str, character: str) -> None:
    # Arrange: an escape is the character to both readers and a line break to neither; it is how
    # Java writes a next line in double quotes
    files = dict(DRAFT["files"])
    files[VERSION_FILE] = files[VERSION_FILE].replace('description: "Pay from', f'description: "Pay{escape} from', 1)

    # Act
    version = config.load(_write(tmp_path / "c", files), None).version("hr-assistant", "v1")

    # Assert
    assert version.description == f"Pay{character} from the tools, policies from the HR documents."
    assert version.testers == ("eric@example.com", "nora@example.com")


# Each row is what Java's Names.emailProblems answers for the same list, taken by running it.
@pytest.mark.parametrize(
    ("emails", "expected"),
    [
        (["eric@example.com", "nora@example.com"], []),
        ([], []),
        (["eric@example.com", "Eric@Example.com"], ["lists eric@example.com twice"]),
        # Only the letters A to Z tell a repeat: admission holds each of these pairs for two people
        (["jos\u00e9@example.com", "jos\u00c9@example.com"], []),
        (["erik@example.com", "eri\u212a@example.com"], []),
        (["mo\ua7cb@example.com", "mo\u0264@example.com"], []),
        (["eric", "*", "eric"], ["lists eric twice", "eric is no e-mail", "* is no e-mail"]),
        (["Eric", "eric"], ["lists eric twice", "Eric is no e-mail", "eric is no e-mail"]),
        (["@"], []),
        ([""], ["must not contain a blank e-mail"]),
        ([None], ["must not contain a blank e-mail"]),
        (["eric@example.com", "", " "], ["must not contain a blank e-mail"]),
        (["Eric Smith@example.com", "eric smith@example.com"],
         ['"eric smith@example.com" has a space in it', "lists eric smith@example.com twice"]),
        (["a\tb@example.com", "a\nb", "A\tB@example.com"],
         ['"a\tb@example.com" has a space in it', '"a\nb" has a space in it', "lists a\tb@example.com twice",
          "a\nb is no e-mail"]),
        # Blank as Java's isBlank and a space as Java's \s, which are not Python's: a no-break space
        # and a next-line are neither, a file separator and an em space are blank and no space
        (["eric\u00a0@example.com"], []),
        (["\u00a0"], ["\u00a0 is no e-mail"]),
        (["a\u0085b@example.com"], []),
        (["\u0085"], ["\u0085 is no e-mail"]),
        (["a\u001cb@example.com"], []),
        (["\u001c"], ["must not contain a blank e-mail"]),
        (["a\u2003b@example.com"], []),
        (["\u2003"], ["must not contain a blank e-mail"]),
    ],
)
def test_given_emails_when_checked_then_problems_mirror_names_email_problems(
        emails: list[str | None], expected: list[str]) -> None:
    # Arrange / Act
    problems = config._email_problems(emails)

    # Assert
    assert problems == expected


def _with_clients(clients: str) -> dict[str, str]:
    return _with(AIRLOCK_FILE, lambda t: t.replace("    callers:\n", f"    clients: {clients}\n    callers:\n"))


def test_given_airlock_with_clients_when_loaded_then_its_versions_access_carries_them(tmp_path: Path) -> None:
    # Arrange
    files = _with_clients("[knime, n8n]")

    # Act
    version = config.load(_write(tmp_path / "c", files), None).version("hr-assistant", "v1")

    # Assert
    assert version.access.clients == ("knime", "n8n")


@pytest.mark.parametrize(
    ("clients", "problem"),
    [
        ("['*']", "Airlock hr-assistant: spec.access.clients * is no wildcard: list each client id"),
        ("[knime, knime]", "Airlock hr-assistant: spec.access.clients lists knime twice"),
        ("[' ']", "Airlock hr-assistant: spec.access.clients must not contain a blank client id"),
        ("[null]", "Airlock hr-assistant: spec.access.clients must not contain a blank client id"),
        ("['kn ime']", 'Airlock hr-assistant: spec.access.clients "kn ime" has a space in it'),
        ("[7]", "Airlock hr-assistant: spec.access.clients[0] must be a string"),
    ],
)
def test_given_unusable_client_when_loaded_then_refused(tmp_path: Path, clients: str, problem: str) -> None:
    # Arrange
    directory = _write(tmp_path / "c", _with_clients(clients))

    # Act / Assert
    with pytest.raises(ConfigurationError, match=re.escape(problem)):
        config.load(directory, None)


def test_given_clients_on_a_space_when_loaded_then_unknown_field(tmp_path: Path) -> None:
    # Arrange
    files = dict(RENDERED["releases"][0]["files"])
    space = next(name for name in files if name.startswith("Space-"))
    files[space] = files[space].replace("  access:\n", "  access:\n    clients: [knime]\n", 1)

    # Act / Assert
    with pytest.raises(ConfigurationError, match="spec.access.clients: unknown field"):
        config.load(_write(tmp_path / "c", files), None)


@pytest.mark.parametrize(
    ("conversations", "problem"),
    [
        # Python counts a boolean among its ints: true would read as one day
        ("{keep: true, retentionDays: true}", "Airlock hr-assistant: spec.conversations.retentionDays must be an integer"),
        ("{keep: true, retentionDays: '30'}", "Airlock hr-assistant: spec.conversations.retentionDays must be an integer"),
        ("{keep: true, retentionDays: 1.5}", "Airlock hr-assistant: spec.conversations.retentionDays must be an integer"),
        # Only true keeps: a text or a number that Python would take for true is refused, not kept
        ("{keep: 'false'}", "Airlock hr-assistant: spec.conversations.keep must be a boolean"),
        ("{keep: 1}", "Airlock hr-assistant: spec.conversations.keep must be a boolean"),
        ("[true]", "Airlock hr-assistant: spec.conversations must be an object"),
    ],
)
def test_given_conversations_of_another_type_when_loaded_then_refused(tmp_path: Path, conversations: str, problem: str) -> None:
    # Arrange
    files = _with(AIRLOCK_FILE, lambda t: t.replace("  space: hr-acme\n", f"  space: hr-acme\n  conversations: {conversations}\n", 1))

    # Act / Assert
    with pytest.raises(ConfigurationError, match=re.escape(problem)):
        config.load(_write(tmp_path / "c", files), None)


@pytest.mark.parametrize(("roles", "expected"), [
    (["ceo", "Finance", "finance"], []),
    ([], []),
    (["*"], ["* is no role: list each role; only callers take * for any"]),
    (["ceo", " "], ["must not contain a blank role"]),
    (["hr admin"], ['"hr admin" has a space in it']),
    (["ceo", "hr", "ceo"], ["lists ceo twice"]),
], ids=["distinct", "none", "star", "blank", "whitespace", "duplicate"])
def test_given_roles_when_checked_then_problems_mirror_names_role_problems(roles, expected):
    # Arrange / Act
    problems = config._role_problems(roles)

    # Assert
    assert problems == expected


@pytest.mark.parametrize(("names", "expected"), [
    (("read_records", "write_note", "eric@example.com"), []),
    (("read_records", None, "", "  "), ["must not contain a blank tool"]),
    (("  ", "read_records", "  "), ["must not contain a blank tool"]),
    (("read records", "write_note", "send\tmail", "read records"),
     ['"read records" has a space in it', '"send\tmail" has a space in it', "lists read records twice"]),
    (("b", "a", "b", "c", "a", "b"), ["lists b twice", "lists a twice"]),
    # Java's blank and space, not Python's: a no-break space is neither, an em space is blank
    (("read\u00a0records",), []),
    (("\u2003",), ["must not contain a blank tool"]),
], ids=["distinct", "blank", "the same blank twice", "whitespace", "repeated", "no-break space", "em space"])
def test_given_names_when_checked_then_problems_mirror_names_problems(names, expected):
    # Arrange / Act
    problems = config._name_problems("tool", names)

    # Assert
    assert problems == expected
