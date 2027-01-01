import pytest
from pydantic import ValidationError
from app.dto.optimization.engine.problem_request import PackageData

@pytest.mark.parametrize("value", [None, 0, 1, 2, 3, 4, 5])
def test_valid_priority_preserved(value):
    p = PackageData(id="synthetic", l=1, w=1, h=1, weight=1, priority=value)
    assert p.priority == value

@pytest.mark.parametrize("value", [-1, 6, 2222, 1.5, True, "3"])
def test_invalid_priority_is_rejected_without_clamping(value):
    with pytest.raises(ValidationError) as error:
        PackageData(id="synthetic", l=1, w=1, h=1, weight=1, priority=value)
    assert error.value.errors()[0]["loc"] == ("priority",)
