"""Chọn ba phương án của Review 3: chồng lấn điểm giao tính trên mọi cặp điểm.

  - `r3_plan.stop_overlap` (số đưa ra màn, khoá xếp hạng của bộ giữ) và khoá của ngăn GROUPED trong hạt nhân là một đại lượng.
"""
from __future__ import annotations

import random

import pytest

from app.ml.lmai import r3_plan as R
from app.ml.lmai.problem import Package, Problem, Stop, Vehicle


def _hop(stop: int, x: float, l: float, z: float = 0.0) -> R.Box:
    return R.Box(f"{stop}-{x}-{z}", x, 0.0, z, l, 100.0, 50.0, stop, 10.0)


def _xem(*boxes: R.Box) -> R.PlanView:
    return R.PlanView(tuple(boxes), True, len(boxes), 600.0, 600.0 * 200 * 200)


def _bai(seed: int, n: int, stops: int) -> Problem:
    """Bài ngẫu nhiên dễ xếp: thùng rộng, kiện nhiều cỡ, xoay đủ sáu hướng, chịu tải."""
    rnd = random.Random(seed)
    xe = Vehicle(inner_l=600, inner_w=220, inner_h=220, max_payload_kg=9000, door_w=215, door_h=215)
    kien = [Package(id=f"K{i}", l=rnd.randrange(40, 100, 5), w=rnd.randrange(40, 80, 5), h=rnd.randrange(30, 70, 5),
                    weight=float(rnd.randrange(10, 40)), stop_index=1 + i % stops, allowed_rotations=list(range(6)))
            for i in range(n)]
    return Problem(xe, kien, [Stop(id=str(s), sequence=s) for s in range(1, stops + 1)], physics_v2=True, review3=True)


# ------------------------------------------------------------------------------------------------ chồng lấn điểm giao
def test_diem_mot_nam_tren_hang_diem_ba_thi_khong_phai_tach_roi():
    """Hàng điểm 3 ở x 0–60 trên sàn, điểm 2 ở 60–120, điểm 1 nằm trên hàng điểm 3: điểm 1 và 3 lẫn trọn 60 cm."""
    plan = _xem(_hop(3, 0, 60), _hop(2, 60, 60), _hop(1, 0, 60, z=50))
    assert R.stop_overlap(plan) == 60.0


@pytest.mark.parametrize("doan, cm", [
    ({1: (400, 600), 2: (200, 400), 3: (0, 200)}, 0),             # tách hẳn, chạm mặt không tính
    ({1: (300, 600), 2: (200, 400), 3: (0, 250)}, 100 + 50),      # chỉ hai cặp kề lẫn nhau
    ({1: (0, 100), 2: (0, 100), 3: (0, 100)}, 3 * 100),           # ba điểm chung một đoạn: ba cặp
    ({1: (0, 100), 2: (500, 600), 3: (200, 300), 4: (50, 150)}, 50),
    ({1: (0, 100), 4: (40, 100)}, 60),                            # điểm không có kiện trên xe thì bỏ qua
    ({2: (0, 100)}, 0),
])
def test_chong_lan_cong_moi_cap_diem_giao(doan, cm):
    assert R.stop_overlap(_xem(*(_hop(s, a, b - a) for s, (a, b) in doan.items()))) == cm


def test_gom_theo_diem_giao_chon_cach_tach_that():
    """Cách đặt điểm 1 lên hàng điểm 3 từng được coi là tách hẳn nên thắng cách chỉ lẫn 10 cm."""
    lan_60 = _xem(_hop(3, 0, 60), _hop(2, 60, 60), _hop(1, 0, 60, z=50))
    lan_10 = _xem(_hop(3, 0, 60), _hop(2, 60, 60), _hop(1, 110, 60, z=50))
    gom = {c.name: c for c in R.select_plans([lan_60, lan_10])}[R.GOM_DIEM_GIAO]
    assert gom.plan is lan_10


# ------------------------------------------------------------------------------------------------ hạt nhân thật
@pytest.fixture(scope="module")
def loi():
    pytest.importorskip("numba")
    from app.ml.lmai import r3_core
    r3_core.warm_up()
    return r3_core


@pytest.mark.parametrize("seed, stops", [(1, 3), (2, 4), (3, 5)])
def test_hat_nhan_xep_hang_gom_bang_dung_so_cua_bo_chon(loi, seed, stops):
    """Khoá của các hạng GROUPED là chồng lấn mọi cặp của chính cách xếp đang giữ."""
    K, M = loi.K, loi.M
    de = _bai(seed, 9, stops)
    enc = M.encode(de)
    S, H = M.new_state(enc.P), M.new_search(enc.P, seed, enc.scale)
    khac_ke = 0
    for luot in range(200):
        K.fresh(enc.P, H, H.new, luot)
        K.try_gene(enc.P, S, H, H.new, K.INF)
        for slot in range(K.GROUPED, K.GROUPED + K.RANKS):
            if H.count[slot] == 0:
                continue
            plan = R.view_of(de, M.placements_of(de, enc, H.rows[slot, :H.count[slot]]), True)
            assert H.keys[slot, 0] / enc.scale == pytest.approx(R.stop_overlap(plan)), (luot, slot)
            doan = R.stop_segments(plan.boxes)
            khac_ke += max(0.0, min(doan[1][1], doan[3][1]) - max(doan[1][0], doan[3][0])) > 0
    assert khac_ke, "không cách nào có điểm 1 và 3 lẫn nhau: test này không thử được gì"
