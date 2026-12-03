import os
import subprocess
import sys


def test_given_no_documents_when_the_pod_starts_then_its_log_goes_to_stdout() -> None:
    # Arrange: the pod's process without any of its variables, so its start fails and logs why
    env = {k: v for k, v in os.environ.items() if not k.startswith(("AISOLATE_", "MANAGEMENT_", "SPRING_"))}

    # Act
    ran = subprocess.run([sys.executable, "-m", "aisolate_tool_server"], env=env, capture_output=True, text=True,
                         timeout=120)

    # Assert: stdout, where the Python airlock and both Java pods log, the stream a log pipeline collects
    assert ran.returncode == 1
    assert "ERROR aisolate.toolserver: the tool server cannot start: AISOLATE_CONFIG_DIR is required" in ran.stdout
    assert "cannot start" not in ran.stderr
