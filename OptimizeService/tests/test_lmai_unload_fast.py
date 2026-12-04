"""`unload_check` của lmai (app/ml/lmai/validate.py) sau khi tăng tốc như UnloadFeasibilityValidator (04/12/2026: loại sớm
kiện bị chặn vĩnh viễn, mỗi đoạn đường chỉ so một lần, thử tham lam trước DFS). Phải cùng kết luận với bản cũ
(`tests/lmai_unload_check_v0.py`): cùng dỡ được / không, cùng mã — trừ kiểu được phép UNLOAD_SEARCH_LIMIT_REACHED → mã LIFO —
và cùng kết luận dỡ được / không với validator của backend.

Số phương án: biến môi trường UNLOAD_EQUIV_PLANS (mặc định 600 cho CI; đã chạy 3.000 ở máy khi làm PR)."""
import os
import random
from collections import Counter

import pytest

from app.config.settings import settings
from app.ml.lmai import validate as LV
from app.ml.lmai.problem import Placement, Problem
from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator as V
from tests.lmai_unload_check_v0 import unload_check_v0
from tests.test_load_balance_search import problem
from tests.test_unload_fast import LIFO_CODES, _blocked_by_door_step, random_plan

pytest.importorskip("numpy")

N_PLANS = int(os.environ.get("UNLOAD_EQUIV_PLANS", "600"))


def to_lmai(pls, pkmap, veh, v2):
    request = problem(list(pkmap.values()), vehicle=veh)
    lm = Problem.from_request(request.model_dump(mode="json"), physics_v2=v2)
    return lm, [Placement(package_id=str(p.package_id), x=p.x, y=p.y, z=p.z, packed_l=p.packed_l, packed_w=p.packed_w,
                          packed_h=p.packed_h, rotation_type=p.rotation_type) for p in pls]


def compare(lm, lm_pls):
    old, new = unload_check_v0(lm, lm_pls), LV.unload_check(lm, lm_pls)
    if old != new:
        assert (old, new) in {("UNLOAD_SEARCH_LIMIT_REACHED", c) for c in LIFO_CODES}, (old, new)
    return old, new


def test_same_verdict_as_before_and_as_backend_on_random_plans(monkeypatch):
    rng = random.Random(20261204)
    stats = Counter()
    for k in range(N_PLANS):
        v2 = k % 2 == 0
        monkeypatch.setattr(settings, "PHYSICS_RULES_V2", v2)
        pls, pkmap, veh, kind = random_plan(rng)
        limit = 20000 if len(pls) <= 12 else 300   # như test_unload_fast: bản cũ không chạy hàng chục giây
        monkeypatch.setattr(LV, "MAX_SEARCH_STATES", limit)
        monkeypatch.setattr(V, "MAX_SEARCH_STATES", limit)
        lm, lm_pls = to_lmai(pls, pkmap, veh, v2)
        old, new = compare(lm, lm_pls)
        backend = V.validate(pls, pkmap, veh)
        assert (new is None) == backend.passed, (new, backend.violation_code)
        stats[(kind != "khong", old or "dat")] += 1
        stats["doi-ma"] += old != new
    print(f"\n{N_PLANS} phương án (lmai):", dict(stats))
    outcomes = {code for (_, code) in (k for k in stats if isinstance(k, tuple))}
    assert "dat" in outcomes and outcomes & set(LIFO_CODES) and "UNLOAD_SEARCH_LIMIT_REACHED" in outcomes


@pytest.mark.parametrize("v2,code", [(True, "LIFO_BLOCKED"), (False, "MULTI_DROP_LIFO_VIOLATION")])
def test_package_blocked_forever_fails_before_search(monkeypatch, v2, code):
    monkeypatch.setattr(LV, "MAX_SEARCH_STATES", 0)
    lm, lm_pls = to_lmai(*_blocked_by_door_step(), v2)
    assert unload_check_v0(lm, lm_pls) == "UNLOAD_SEARCH_LIMIT_REACHED"
    assert LV.unload_check(lm, lm_pls) == code
