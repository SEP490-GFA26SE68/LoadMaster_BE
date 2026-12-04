"""Kiểm dỡ hàng nhanh (UnloadFeasibilityValidator, 04/12/2026): loại sớm kiện bị chặn vĩnh viễn, `path_clear` vectorized,
thử tham lam trước khi DFS. Phải cùng kết luận với bản trước khi tăng tốc (`tests/unload_validator_v0.py`): cùng đạt /
không, cùng trình tự dỡ khi đạt, cùng mã lỗi — trừ đúng một kiểu được phép: bản cũ hết giới hạn trạng thái
(UNLOAD_SEARCH_LIMIT_REACHED) còn bản mới chứng minh được là không dỡ được (LIFO_BLOCKED / MULTI_DROP_LIFO_VIOLATION) nhờ
bước loại sớm.

Số phương án ngẫu nhiên: biến môi trường UNLOAD_EQUIV_PLANS (mặc định 600 cho CI; đã chạy 3.000 ở máy khi làm PR)."""
import os
import random
import sys
from collections import Counter

import pytest

from app.config.settings import settings
from app.dto.optimization.engine.problem_request import ObstacleData
from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator as V
from tests.test_load_balance_search import package, placement, vehicle
from tests.unload_validator_v0 import UnloadFeasibilityValidatorV0 as V0

pytest.importorskip("numpy")

N_PLANS = int(os.environ.get("UNLOAD_EQUIV_PLANS", "600"))
LIFO_CODES = ("LIFO_BLOCKED", "MULTI_DROP_LIFO_VIOLATION")


def _overlaps(a, b):
    return all(min(a[k] + a[k + 3], b[k] + b[k + 3]) - max(a[k], b[k]) > 1e-6 for k in range(3))


def _obstacles(rng, kind, L, W):
    if kind == "hoc-banh":    # hai hốc bánh như PR #166, giữa thùng theo X
        x, lb = round(L * 0.55), rng.random() < 0.5
        return [ObstacleData(id=1, type="WHEEL_ARCH", x=x, y=0, z=0, length=110, width=25, height=32, load_bearing=lb),
                ObstacleData(id=2, type="WHEEL_ARCH", x=x, y=W - 25, z=0, length=110, width=25, height=32,
                             load_bearing=lb)]
    if kind == "be-cua":      # bệ ngang cả thùng sát cửa: kiện cao phía sau không nâng qua được → bị chặn vĩnh viễn
        return [ObstacleData(id=1, type="OTHER", x=L - 50, y=0, z=0, length=50, width=W, height=rng.randint(25, 70),
                             load_bearing=False)]
    if kind == "khoi":        # một hai khối ngẫu nhiên trên sàn
        return [ObstacleData(id=i + 1, type="OTHER", x=rng.randint(0, L - 80), y=rng.randint(0, W - 60), z=0,
                             length=rng.randint(30, 80), width=rng.randint(30, 60), height=rng.randint(20, 120),
                             load_bearing=rng.random() < 0.5)
                for i in range(rng.randint(1, 2))]
    return []


def random_plan(rng, n_max=30):
    """Phương án hợp lệ về hình học: kiện xếp thành cột trên lưới ô (kiện trên cùng mặt đáy với kiện dưới nên luôn
    được đỡ đủ), tránh vật cản. Điểm giao theo X (gần cửa giao trước — thường đậu) hoặc ngẫu nhiên (có kiện chặn)."""
    L, W, H = rng.choice([300, 420, 520, 620]), rng.choice([160, 200, 240]), rng.choice([170, 210, 250])
    veh_kw = dict(inner_l=L, inner_w=W, inner_h=H, door_w=W - rng.choice([0, 20, 30]), door_h=H - rng.choice([0, 20, 40]))
    kind = rng.choice(["khong", "khong", "hoc-banh", "be-cua", "khoi"])
    obstacles = _obstacles(rng, kind, L, W)
    obs_boxes = [(o.x, o.y, o.z, o.length, o.width, o.height) for o in obstacles]
    cl, cw = rng.randint(40, 90), rng.randint(40, 80)
    cells = [(cx * cl, cy * cw) for cx in range(L // cl) for cy in range(W // cw)]
    rng.shuffle(cells)
    p_cell, n_stops, by_x = rng.uniform(0.3, 0.9), rng.randint(1, 4), rng.random() < 0.5
    pkgs, pls = [], []
    for x0, y0 in cells:
        if len(pkgs) >= n_max:
            break
        if rng.random() > p_cell:
            continue
        l, w, z = cl - rng.randint(0, 8), cw - rng.randint(0, 8), 0.0
        for _ in range(rng.randint(1, 3)):
            h = rng.randint(25, 120)
            box = (x0, y0, z, l, w, h)
            if z + h > H or len(pkgs) >= n_max or any(_overlaps(box, o) for o in obs_boxes):
                break
            stop = (1 + int((L - x0) * n_stops / (L + 1))) if by_x else rng.randint(1, n_stops)
            pkg = package(f"P{len(pkgs)}", stop=stop, weight=rng.uniform(5, 40), l=l, w=w, h=h,
                          max_stack_weight_kg=5000)
            pkgs.append(pkg)
            pls.append(placement(pkg, x0, y0, z))
            z += h
    return pls, {str(p.id): p for p in pkgs}, vehicle(obstacles=obstacles, **veh_kw), kind


def _verdict(result):
    return result.passed, result.violation_code, list(result.unload_sequence)


def compare(placements, packages_map, veh):
    """(bản cũ, bản mới); lỗi nếu khác nhau ngoài kiểu được phép."""
    old, new = V0.validate(placements, packages_map, veh), V.validate(placements, packages_map, veh)
    if _verdict(old) != _verdict(new):
        assert not old.passed and not new.passed, (_verdict(old), _verdict(new))
        assert (old.violation_code, new.violation_code) in {("UNLOAD_SEARCH_LIMIT_REACHED", c) for c in LIFO_CODES}, \
            (_verdict(old), _verdict(new))
    return old, new


def test_same_verdict_as_before_on_random_plans(monkeypatch):
    rng = random.Random(20261204)
    stats = Counter()
    for k in range(N_PLANS):
        monkeypatch.setattr(settings, "PHYSICS_RULES_V2", k % 2 == 0)
        pls, pkmap, veh, kind = random_plan(rng)
        # Bài lớn: giới hạn trạng thái nhỏ (cùng cho hai bản) để bản cũ không chạy hàng chục giây và có ca hết giới hạn.
        limit = 20000 if len(pls) <= 12 else 300
        monkeypatch.setattr(V, "MAX_SEARCH_STATES", limit)
        monkeypatch.setattr(V0, "MAX_SEARCH_STATES", limit)
        old, new = compare(pls, pkmap, veh)
        stats[(kind != "khong", "dat" if old.passed else old.violation_code)] += 1
        stats["doi-ma"] += old.violation_code != new.violation_code
    print(f"\n{N_PLANS} phương án:", dict(stats))
    outcomes = {code for (_, code) in (k for k in stats if isinstance(k, tuple))}
    assert "dat" in outcomes and outcomes & set(LIFO_CODES) and "UNLOAD_SEARCH_LIMIT_REACHED" in outcomes
    assert any(k[0] for k in stats if isinstance(k, tuple))   # có ca có vật cản


def _blocked_by_door_step():
    """Một kiện cao 160 cm sau bệ cửa cao 60 cm (cửa 210 cm: nâng tối đa 50 cm) → không bao giờ ra được."""
    tall = package("TALL", stop=1, l=60, w=60, h=160)
    small = [package(f"S{i}", stop=1, l=40, w=40, h=40) for i in range(6)]
    pls = [placement(tall, 0, 90, 0)] + [placement(p, 100 + 60 * i, 20, 0) for i, p in enumerate(small)]
    step = ObstacleData(id=1, type="OTHER", x=570, y=0, z=0, length=50, width=240, height=60, load_bearing=False)
    return pls, {str(p.id): p for p in [tall, *small]}, vehicle(obstacles=[step])


@pytest.mark.parametrize("v2,code", [(True, "LIFO_BLOCKED"), (False, "MULTI_DROP_LIFO_VIOLATION")])
def test_package_blocked_forever_fails_before_search(monkeypatch, v2, code):
    """Bước loại sớm chạy trước khi tìm trình tự: kể cả khi không cho tìm trạng thái nào, kết luận vẫn là không dỡ được
    (bản cũ chỉ báo hết giới hạn tìm kiếm)."""
    monkeypatch.setattr(settings, "PHYSICS_RULES_V2", v2)
    monkeypatch.setattr(V, "MAX_SEARCH_STATES", 0)
    monkeypatch.setattr(V0, "MAX_SEARCH_STATES", 0)
    pls, pkmap, veh = _blocked_by_door_step()
    old, new = compare(pls, pkmap, veh)
    assert old.violation_code == "UNLOAD_SEARCH_LIMIT_REACHED"
    assert (new.passed, new.violation_code) == (False, code)
    assert "TALL" in new.detail


def _deep_plan(n_cols=120, per_col=4):
    """480 kiện nhỏ một điểm giao, xếp cột 4 tầng trên lưới — dỡ được."""
    pkgs, pls = [], []
    for c in range(n_cols):
        x0, y0 = (c % 30) * 20, (c // 30) * 20
        for k in range(per_col):
            p = package(f"D{c}-{k}", stop=1, l=20, w=20, h=20, max_stack_weight_kg=5000)
            pkgs.append(p)
            pls.append(placement(p, x0, y0, 20 * k))
    return pls, {str(p.id): p for p in pkgs}, vehicle()


def test_greedy_unloads_plan_deeper_than_recursion_limit():
    """Thử tham lam chạy bằng vòng lặp: DFS đệ quy sâu bằng số kiện nên phương án dỡ được cỡ 1.000 kiện chạm giới hạn
    đệ quy mặc định (1.000) của Python. Test hạ giới hạn xuống 300 để dùng phương án 480 kiện cho nhanh."""
    pls, pkmap, veh = _deep_plan()
    limit = sys.getrecursionlimit()
    sys.setrecursionlimit(300)
    try:
        with pytest.raises(RecursionError):
            V0.validate(pls, pkmap, veh)
        result = V.validate(pls, pkmap, veh)
    finally:
        sys.setrecursionlimit(limit)
    assert result.passed and len(result.unload_sequence) == len(pls)


def test_greedy_returns_the_dfs_sequence(monkeypatch):
    """Khi tham lam đi hết, trình tự là đúng nhánh đầu tiên của DFS: cùng trình tự với bản cũ trên phương án đậu."""
    rng = random.Random(7)
    checked = 0
    while checked < 40:
        pls, pkmap, veh, _ = random_plan(rng, n_max=20)
        old, new = compare(pls, pkmap, veh)
        if old.passed:
            assert new.unload_sequence == old.unload_sequence
            checked += 1


def test_remote_result_checks_share_one_deadline(monkeypatch):
    """Kết quả của bộ giải từ xa (OPTIMIZATION_ENGINE_URL): mọi phương án (chính + A / B / C) kiểm trong cùng một hạn
    time_limit_sec tính một lần — trước đây mỗi phương án được hạn mới, kiểm dỡ hàng chậm thì kéo tới ~4 × time_limit."""
    from app.service.optimize import optimization_client as OC
    from tests.test_load_balance_search import problem

    request = problem([package(f"P{i}", stop=1 + i % 2) for i in range(6)], time_limit_sec=30)
    result = OC.OptimizationClient(engine_url="").solve_candidates(request)
    assert result.candidates
    deadlines = []
    monkeypatch.setattr(OC, "validate_plan", lambda pls, veh, meta, deadline, **kw: deadlines.append(deadline) or [])
    clock = iter(range(1000, 100000))   # đồng hồ đổi sau mỗi lần đọc (monotonic trên Windows chỉ đổi mỗi ~15 ms)
    monkeypatch.setattr(OC.time, "monotonic", lambda: float(next(clock)))
    OC.OptimizationClient._validated_remote(request, result)
    assert len(deadlines) == 1 + len(result.candidates)
    assert len(set(deadlines)) == 1
