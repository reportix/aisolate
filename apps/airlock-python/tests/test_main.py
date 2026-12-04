import dataclasses

import pytest
from aisolate import Stage
from aisolate_runtime import config

from aisolate_airlock.__main__ import door_limit, seconds, size, version_of
from aisolate_airlock.exchange import Airlock


@pytest.mark.parametrize(("text", "expected"), [("8m", 480), ("90s", 90), ("500ms", 0.5), ("1h", 3600),
                                                ("PT8M", 480), ("PT1M30S", 90), ("1500", 1.5)])
def test_given_spring_duration_when_read_then_seconds(text, expected):
    # Act
    read = seconds(text)

    # Assert
    assert read == expected


@pytest.mark.parametrize(("text", "expected"), [("64MB", 64 << 20), ("1KB", 1024), ("100", 100), ("2gb", 2 << 30)])
def test_given_spring_data_size_when_read_then_bytes(text, expected):
    # Act
    read = size(text)

    # Assert
    assert read == expected


def _served(testers: tuple[str, ...] | None = None, keeps_conversations: bool = False) -> config.Version:
    return config.Version(
        name="hr-v1", space="acme", airlock="hr", label="v1", description=None, prompt="Answer HR questions.",
        tools=("read_my_records",), handlers={Stage.CONTEXT_PREPARATOR: ("Docs",), Stage.CONVERSATION_MEMORY: (),
                                              Stage.ANSWER_VERIFIER: ("Check",)},
        llm="granite", llms=(config.Llm("granite", "ollama", "http://ollama:11434", "granite4.1:8b"),
                             config.Llm("nomic", "ollama", "http://ollama:11434", "nomic-embed-text")),
        data_sources=(config.DataSource("hr", "jdbc:postgresql://db/hr", "s"),),
        access=config.Access(("employee",), ("acme-chat",), ("knime",)),
        code=config.Code("sha256:" + "0" * 64, ("read_my_records",), "python"), testers=testers,
        keeps_conversations=keeps_conversations)


def test_given_served_version_when_mapped_then_the_airlock_definition_of_java():
    # Arrange
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": _served()})

    # Act
    airlock = version_of(configuration, "hr", "v1")

    # Assert
    assert (airlock.space, airlock.id, airlock.version, airlock.revision, airlock.model) == (
        "acme", "hr", "v1", "7b2280eab4b5", "ollama")
    assert (airlock.context_preparators, airlock.memories, airlock.verifiers) == (("Docs",), (), ("Check",))
    assert (airlock.data_sources, airlock.roles, airlock.callers, airlock.clients) == (
        ("hr",), ("employee",), ("acme-chat",), ("knime",))
    assert airlock.pin == {"airlock": "hr", "version": "v1", "revision": "7b2280eab4b5"}


@pytest.mark.parametrize("keeps", [True, False], ids=["keeps", "keeps-none"])
def test_given_an_airlock_that_keeps_conversations_or_none_when_mapped_then_the_airlock_says_so(keeps):
    # Arrange
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": _served(keeps_conversations=keeps)})

    # Act
    airlock = version_of(configuration, "hr", "v1")

    # Assert
    assert airlock.keeps_conversations is keeps


def test_given_an_airlock_built_without_the_setting_when_read_then_it_keeps_no_conversations():
    # Arrange / Act
    airlock = Airlock(space="acme", id="hr", version="v1", revision="7b2280eab4b5", model="ollama", roles=("employee",),
                      callers=("acme-chat",), tools=(), data_sources=(), system_prompt="Answer HR questions.",
                      testers=None)

    # Assert: off unless said
    assert airlock.keeps_conversations is False


@pytest.mark.parametrize("testers", [None, ("eric@example.com", "nora@example.com"), ()],
                         ids=["no draft", "a draft", "a draft nobody can ask"])
def test_given_served_version_when_mapped_then_the_airlock_carries_its_testers(testers):
    # Arrange
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": _served(testers)})

    # Act
    airlock = version_of(configuration, "hr", "v1")

    # Assert: none stays none, a version that is no draft, never a draft without testers
    assert airlock.testers == testers
    assert (airlock.testers is None) == (testers is None)


def test_given_airlock_when_made_without_testers_then_refused():
    # Arrange: a default would read a forgotten list as a version that is no draft, open to everyone its airlock admits
    [testers] = [field for field in dataclasses.fields(Airlock) if field.name == "testers"]

    # Act / Assert
    assert testers.default is dataclasses.MISSING and testers.default_factory is dataclasses.MISSING


@pytest.mark.parametrize(("airlock", "label"), [("sales", "v1"), ("hr", "v2")], ids=["airlock", "version"])
def test_given_unserved_version_when_mapped_then_refused_naming_it(airlock, label):
    # Arrange
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": _served()})

    # Act / Assert
    with pytest.raises(ValueError, match=f"^AISOLATE_AIRLOCK {airlock} with AISOLATE_VERSION {label} is no served version$"):
        version_of(configuration, airlock, label)


@pytest.mark.parametrize("tool_callers", [(), ("agents", "knime")], ids=["none", "two"])
def test_given_served_version_when_mapped_then_the_airlock_carries_its_tool_callers(tool_callers):
    # Arrange: knime is one of the airlock's machine clients too; each list is read on its own
    access = config.Access(("employee",), ("acme-chat",), ("knime",), tool_callers)
    configuration = config.Configuration("7b2280eab4b5", {"hr-v1": dataclasses.replace(_served(), access=access)})

    # Act
    airlock = version_of(configuration, "hr", "v1")

    # Assert
    assert (airlock.tool_callers, airlock.clients) == (tool_callers, ("knime",))


@pytest.mark.parametrize(("env", "named", "share"), [
    pytest.param({}, 30, 30, id="the defaults, as Java's"),
    pytest.param({"AISOLATE_TOOLS_CALLS_PER_MINUTE": "12", "AISOLATE_TOOLS_PODS": "4"}, 12, 3, id="rendered"),
    pytest.param({"AISOLATE_TOOLS_CALLS_PER_MINUTE": "", "AISOLATE_TOOLS_PODS": ""}, 30, 30, id="empty"),
])
def test_given_the_tools_settings_when_read_then_the_door_limits_each_person_to_the_pods_share(env, named, share):
    # Arrange: platform.tools.callsPerMinute, and the Deployment's replicas

    # Act
    limit = door_limit(env)

    # Assert: the refusal names the install's figure, each pod admits its share of it
    assert (limit.calls_per_minute, limit.share) == (named, share)


@pytest.mark.parametrize("env", [{"AISOLATE_TOOLS_CALLS_PER_MINUTE": "0"}, {"AISOLATE_TOOLS_PODS": "0"},
                                 {"AISOLATE_TOOLS_CALLS_PER_MINUTE": "thirty"}], ids=["no call", "no pod", "no number"])
def test_given_tools_settings_no_install_renders_when_read_then_the_start_is_refused(env):
    # Arrange, Act, Assert: main makes the error its one log line and exits 1
    with pytest.raises(ValueError):
        door_limit(env)
