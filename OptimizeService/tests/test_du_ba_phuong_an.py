"""Chọn ba phương án của Review 3: chồng lấn điểm giao tính trên mọi cặp điểm, và đủ ba phương án khi bài có đủ cách xếp.

  - `r3_plan.stop_overlap` (số đưa ra màn, khoá xếp hạng của bộ giữ) và khoá của ngăn GROUPED trong hạt nhân là một đại lượng.
  - Hết giờ mà chưa đủ ba thì được lấn một quãng có trần để kiểm nốt, tìm nốt; bài không có cách thứ ba thì trả số thật.
"""
from __future__ import annotations

import random
import time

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


# ------------------------------------------------------------------------------------------------ đủ ba phương án khi hết giờ
@pytest.fixture
def rong_gio(loi, monkeypatch):
    """Nới quãng lấn để kết quả không tuỳ máy nhanh hay chậm; trần thật có test riêng ở dưới."""
    monkeypatch.setattr(loi, "PLANS_SEC", 30.0)
    monkeypatch.setattr(loi, "PLANS_SHARE", 1.0)
    return loi


def _het_gio(loi, de, luot, max_evals=None):
    """Một lời gọi của lõi đã thử `luot` cách dựng rồi hết giờ, chưa kiểm cách xếp nào."""
    job = loi._Job(de, loi.M.encode(de), 60.0, 7, max_evals, R.PlanPool(), time.monotonic(), None)
    for kind in range(luot):
        job.attempt(kind)
    job.deadline = time.monotonic() - 0.01
    return job


def _du_kien(job):
    """Các cách xếp đủ kiện khác nhau mà hạt nhân đang giữ."""
    H = job.H
    return {H.rows[s, :H.count[s]].tobytes() for s in range(len(H.count)) if s not in (0, 1) and H.count[s] == job.n}


def test_het_gio_thi_cac_cach_hat_nhan_dang_giu_van_duoc_kiem_cho_du_ba(rong_gio):
    """Bản cũ: hết giờ là bỏ mọi cách xếp sau cách đầu tiên, dù hạt nhân đã có sẵn cách thứ hai, thứ ba."""
    K = rong_gio.K
    job = _het_gio(rong_gio, _bai(4, 9, 3), 60)
    assert len(_du_kien(job)) >= 3
    job.harvest((K.SHORT, K.GROUPED, K.LOWEST))
    job.next_best()
    plans = job.pool.select()
    assert [c.name for c in plans] == list(R.PLAN_NAMES)
    assert len({R.signature(c.plan) for c in plans}) == 3


def test_het_gio_khi_moi_gap_mot_cach_thi_tim_not_cho_du_ba(rong_gio):
    """SA mới chạy được vài lượt: hạt nhân cũng chưa có đủ ba cách để kiểm, phải tìm nốt trong quãng lấn."""
    K = rong_gio.K
    job = _het_gio(rong_gio, _bai(4, 9, 3), 1)
    job.harvest((K.SHORT, K.GROUPED, K.LOWEST))
    job.next_best()
    assert len(job.pool.select()) < 3
    job.more_plans()
    plans = job.pool.select()
    assert len(plans) == 3
    assert all(c.plan.complete for c in plans)


def test_bai_chi_co_mot_cach_xep_thi_tra_mot_va_dung_o_tran(loi):
    """Một kiện vừa khít thùng: không có cách thứ hai, không được bịa, và không tìm quá quãng lấn."""
    xe = Vehicle(inner_l=100, inner_w=100, inner_h=100, max_payload_kg=900, door_w=100, door_h=100)
    de = Problem(xe, [Package(id="K", l=100, w=100, h=100, weight=10.0, stop_index=1, allowed_rotations=[0])],
                 [Stop(id="1", sequence=1)], physics_v2=True, review3=True)
    job = _het_gio(loi, de, 1)
    job.limit = 0.4
    job.harvest((loi.K.SHORT, loi.K.GROUPED, loi.K.LOWEST))
    job.next_best()
    job.more_plans()
    assert len(job.pool.select()) == 1
    assert time.monotonic() >= job.deadline + job.grace() - job.check_sec


def _bai_mot_cach() -> Problem:
    xe = Vehicle(inner_l=100, inner_w=100, inner_h=100, max_payload_kg=900, door_w=100, door_h=100)
    return Problem(xe, [Package(id="K", l=100, w=100, h=100, weight=10.0, stop_index=1, allowed_rotations=[0])],
                   [Stop(id="1", sequence=1)], physics_v2=True, review3=True)


@pytest.mark.parametrize("until_full", [True, False])
def test_dung_som_thi_chi_tim_not_trong_quang_lan(loi, until_full):
    """Lượt dừng trước hạn (đã đủ kiện, hay bài chỉ có một kiện): không được tìm cách thứ ba tới tận hạn còn xa."""
    pool, t0 = R.PlanPool(), time.monotonic()
    ket = loi.solve_core(_bai_mot_cach(), 20.0, pool=pool, until_full=until_full)
    assert ket.complete and len(pool.select()) == 1
    assert time.monotonic() - t0 < loi.PLANS_SEC + 2.0


def test_noi_goi_chi_can_mot_phuong_an_thi_khong_lan_gio(loi):
    """Xếp thử xe (`review3_core.probe`) chỉ hỏi có đủ kiện không: giờ lấn là giờ của bước kiểm ngay sau nó."""
    job = _het_gio(loi, _bai(4, 9, 3), 1)
    job.pool = R.PlanPool(wanted=1)
    job.harvest((loi.K.SHORT,))
    assert len(job.pool.select()) == 1 and job.grace() == 0.0
    truoc = job.evals
    job.more_plans()
    assert job.evals == truoc


def test_xep_thu_xe_chi_can_mot_phuong_an(monkeypatch):
    from app.service.optimize import review3_core

    thay = []
    monkeypatch.setattr(review3_core, "_leg", lambda lm, built, pool, *_: thay.append(pool.wanted) or 1)
    assert review3_core.probe(object(), [], 0.0, 1)[0] and thay == [1]


def test_quang_lan_co_tran_va_chi_khi_thieu_phuong_an(loi):
    job = _het_gio(loi, _bai(4, 9, 3), 60)
    assert job.grace() == 1.0                # ngân sách 60 giây: trần cứng
    job.limit = 2.0
    assert job.grace() == 0.5                # ngân sách ngắn: không quá một phần tư
    job.deadline = time.monotonic() + 60.0
    job.harvest((loi.K.SHORT, loi.K.GROUPED, loi.K.LOWEST))
    job.next_best()
    assert len(job.pool.select()) == 3 and job.grace() == 0.0
    job.pool = None
    assert job.grace() == 0.0                # nơi gọi không cần ba phương án


def test_theo_so_luot_thi_khong_tim_them_va_lap_lai_duoc(rong_gio):
    """`max_evals` là trần thật: quãng lấn không được thêm lượt nào, và hai lần chạy giống hệt nhau."""
    def chay():
        pool = R.PlanPool()
        ket = rong_gio.solve_core(_bai(5, 9, 3), 60.0, seed=3, max_evals=40, pool=pool)
        return ket.evals, [(c.name, c.alternative, R.signature(c.plan)) for c in pool.select()]
    job = _het_gio(rong_gio, _bai(4, 9, 3), 1, max_evals=1)
    truoc = job.evals
    job.more_plans()
    assert job.evals == truoc
    assert chay() == chay()


def test_bo_giu_khong_tut_duoi_ba_khi_them_cach_tot_hon():
    """Bước dồn nén, xếp nốt phía sau đưa thêm cách tốt hơn vào bộ giữ: có thể thay, không được làm còn hai."""
    pool = R.PlanPool()
    for i in range(3):
        pool.add(_xem(_hop(2, 0, 60), _hop(1, 60 + 10 * i, 60)))
    assert len(pool.select()) == 3
    for i in range(6):
        pool.add(_xem(_hop(2, 0, 60), _hop(1, 60, 60 - 5 * i)))
        assert len({R.signature(c.plan) for c in pool.select()}) == 3
