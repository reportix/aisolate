from typing import Any

import pytest
from conftest import case_file

from aisolate_runtime import bedrock

# Python signs with the Region and needs no residency: the notice and the cross-Region setting are
# the backend's, the AIsolate UI's and the controller's.
REGIONS = case_file("llm/bedrock.json")["regions"]


@pytest.mark.parametrize("case", REGIONS, ids=[c["url"] for c in REGIONS])
def test_given_a_url_when_its_region_is_read_then_the_cases_region(case: dict[str, Any]) -> None:
    # Arrange
    url = case["url"]

    # Act
    region = bedrock.region(url)

    # Assert
    assert region == case["region"]
