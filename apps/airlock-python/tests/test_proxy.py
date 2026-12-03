import pytest
from support import egress

from aisolate_airlock import llm

pytestmark = pytest.mark.anyio


@pytest.mark.parametrize(("url", "tunnels"), [("https://models.example.com", ["models.example.com:443"]),
                                              ("https://ollama.aisolate.svc:11434", [])],
                         ids=["external", "no-proxy"])
async def test_given_controllers_proxy_env_when_the_model_is_asked_then_https_goes_through_egress_unless_no_proxy(
        monkeypatch, url, tunnels):
    # Arrange
    server, seen = egress()
    monkeypatch.setenv("HTTPS_PROXY", f"http://127.0.0.1:{server.server_port}")
    monkeypatch.setenv("NO_PROXY", "localhost,.svc,.cluster.local")
    model = llm.Ollama("qwen", url, "qwen", read_timeout=2.0)

    # Act
    with pytest.raises(llm.ModelUnavailable):
        await model.chat([{"role": "user", "content": "q"}])

    # Assert
    assert seen == tunnels
