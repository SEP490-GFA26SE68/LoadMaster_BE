"""Nối lõi xếp mới (`app/ml/lmai/r3_core.py`) vào gói PRO và ULTIMATE, cờ PACKING_LOI_MOI (KE-HOACH-NANG-CAP-XEP-DAY mục
2.3).

  - Cờ tắt: không đụng tới lõi, không nạp numba.
  - Cờ bật (mặc định): lõi thay chuỗi SA / Lumo Ultimate, cùng ngân sách 8 / 30 giây, nhận sẵn các bản dựng M9; mọi phương án của
    lõi qua luật của service, bản bị từ chối thì bỏ và ghi log.
  - Lõi hỏng, thiếu numba, chưa biên dịch xong hay không nhận dữ liệu của bài: job chạy đúng chuỗi cũ, có cảnh báo.
  - Hết phần giờ đó mà còn kiện chưa xếp thì lõi chạy tiếp tới trần riêng của gói (25 / 55 giây) và dừng ngay khi đã đủ; đủ
    sẵn rồi, hay chắc chắn không đủ được, thì không chạy lâu hơn.
  - ULTIMATE làm đúng các lượt của PRO trước rồi mới tìm tiếp, nên không kém PRO.
  - Kiện ghim, gói BASIC và phần thử xe nhỏ hơn không đi qua lõi mới.
"""
from __future__ import annotations

import asyncio
import dataclasses
import importlib
import logging
import subprocess
import sys
import threading
import time
from pathlib import Path
from types import SimpleNamespace

import pytest

from app.config.settings import Settings, settings
from app.constant.optimization.plan_algorithm import PlanAlgorithm
from app.dto.optimization.engine.problem_request import PinnedData
from app.ml import lmai
from app.ml.lmai import lumo_ultimate, r3_plan
from app.ml.lmai import sa as lm_sa
from app.ml.lmai.validate import final_checks
from app.service.optimize import lmai_builder, review3_core, review3_plans
from app.service.optimize.optimization_client import OptimizationClient
from app.service.optimize.run_seed import chain_seed
from tests import review3_gd3_chup as chup
from tests.review3_bai import bai
from tests.test_review3_do_day import _cut_tail

PRO = ("pro-v1", 24, {"algorithm": "EP_DBLF_GA"}, {}, True)
ULTIMATE = ("ultimate-j", 26, {"algorithm": "EP_DBLF_GA_AI"}, {}, True)
HAI_GOI = pytest.mark.parametrize("ca", [PRO, ULTIMATE], ids=["pro", "ultimate"])
MA_CU = {PRO[0]: PlanAlgorithm.SA.value, ULTIMATE[0]: PlanAlgorithm.LUMO_ULTIMATE.value}
MA_MOI = {PRO[0]: "SA_V2", ULTIMATE[0]: "LUMO_ULTIMATE_V2"}


@pytest.fixture(autouse=True)
def tien_trinh_moi(monkeypatch):
    """Mỗi test như một tiến trình vừa mở: chưa biên dịch gì."""
    monkeypatch.setattr(review3_core, "_thread", None)
    monkeypatch.setattr(review3_core, "_ready", False)
    monkeypatch.setattr(review3_core, "_reason", "chưa biên dịch xong")
    monkeypatch.setattr(settings, "OPTIMIZATION_PARALLEL_WORKERS", 0)


class LoiGia:
    """Lõi giả: ghi lại lời gọi, đưa vào bộ giữ phương án mà test chọn (`tim`: bài → PlanResult)."""

    def __init__(self, tim=None, loi: Exception | None = None, du_lieu_sai=(), cham: float = 0.0, tu_choi=(0, 0),
                 du_suc: bool = True):
        self.tim, self.loi, self.du_lieu_sai, self.cham = tim, loi, list(du_lieu_sai), cham
        self.tu_choi = tu_choi      # số cách xếp của lõi, số bản dựng M9 mà trọng tài từ chối
        self.du_suc = du_suc        # lõi trả lời gì khi được hỏi xe có thể chứa hết kiện không
        self.goi: list[SimpleNamespace] = []
        self.bien_dich = 0

    def warm_up(self):
        self.bien_dich += 1

    class Board:
        """Bảng chung giả: chỉ cần phân biệt được bảng nào với bảng nào."""

    def may_hold_all(self, problem):
        return self.du_suc

    def solve_core(self, problem, time_limit_s, seed=0, max_evals=None, pool=None, built=None, board=None, until_full=False):
        self.goi.append(SimpleNamespace(bai=problem, gio=time_limit_s, seed=seed, luot=max_evals, built=built, bang=board,
                                        toi_khi_du=until_full,
                                        trong_bo_giu=len(pool.kept())))
        time.sleep(self.cham)
        if self.loi is not None:
            raise self.loi
        if self.tim is not None:
            r3_plan.pool_add_result(pool, self.tim(problem))
        return SimpleNamespace(placements=[], evals=7, wall_s=0.0,
                               stats={"input": self.du_lieu_sai, "rejected": self.tu_choi[0], "stop": "evals",
                                      "built": len(built), "built_rejected": self.tu_choi[1],
                                      "source": "SA"})


def _bat(monkeypatch, loi, san_sang: bool = True):
    monkeypatch.setattr(settings, "PACKING_LOI_MOI", True)
    monkeypatch.setattr(review3_core, "_core", lambda: loi)
    if san_sang:
        assert review3_core.wait_ready(5)
    return loi


def _khong_chay_chuoi_cu(monkeypatch):
    def hong(*a, **kw):
        raise AssertionError("chuỗi cũ không được chạy")

    monkeypatch.setattr(lm_sa, "anneal", hong)
    monkeypatch.setattr(lumo_ultimate.LumoUltimate, "search", hong)


def _job(monkeypatch, ca, luot: int | None = chup.SEARCH_EVALS):
    """Một job trọn vẹn như dịch vụ chạy; `luot`: tìm kiếm dừng theo số lượt cho tất định."""
    with monkeypatch.context() as mp:
        if luot is not None:
            chup.patch_search(mp, luot)
        chup.set_case_flags(mp, ca)
        return chup.run(ca)


def _ma(layout) -> str:
    return layout.algorithm_name


@pytest.fixture
def thieu_ba_kien(monkeypatch):
    """Bản dựng M9 nào cũng thiếu ba kiện và không bước cải thiện nào chạy: bản đủ kiện chỉ có thể đến từ chuỗi tìm
    kiếm. Trả hàm dựng thật."""
    that = lmai_builder._build
    monkeypatch.setattr(lmai_builder, "_build", lambda lm, name: _cut_tail(that(lm, name), 3))
    monkeypatch.setattr(review3_plans, "improved_layouts", lambda *a, **kw: [])
    monkeypatch.setenv("LMAI_TIM_DON", "0")
    return that


@pytest.fixture
def ban_m9_dai(monkeypatch):
    """Bản dựng M9 nào cũng là bản EP-DBLF đủ kiện với khối hàng lùi về phía cửa vài cm, nên lõi trả bản không lùi thì hơn hẳn; không
    bước cải thiện nào chạy. Trả hàm dựng thật."""
    that = lmai_builder._build

    def lui(lm, name):
        res = that(lm, "EP-DBLF")
        d = min(5.0, lm.vehicle.inner_l - max(p.x + p.packed_l for p in res.placements))
        assert d > 0 and not res.unplaced, (d, lm.vehicle.inner_l, len(res.unplaced))
        dat = [dataclasses.replace(p, x=p.x + d) for p in res.placements]
        return dataclasses.replace(res, placements=dat, verdict=final_checks(lm, dat))

    monkeypatch.setattr(lmai_builder, "_build", lui)
    monkeypatch.setattr(review3_plans, "improved_layouts", lambda *a, **kw: [])
    monkeypatch.setenv("LMAI_TIM_DON", "0")
    return that


# ---------------------------------------------------------------------------------------------------------- cờ
def test_co_mac_dinh_bat():
    assert Settings.model_fields["PACKING_LOI_MOI"].default is True


@HAI_GOI
def test_co_tat_thi_khong_dung_toi_loi(monkeypatch, ca):
    def hong():
        raise AssertionError("cờ tắt mà vẫn nạp lõi mới")

    monkeypatch.setattr(settings, "PACKING_LOI_MOI", False)
    monkeypatch.setattr(review3_core, "_core", hong)
    review3_core.start_warm_up()
    assert review3_core._thread is None
    assert review3_core.wait_ready(0) is False
    assert _job(monkeypatch, ca).candidates


# ------------------------------------------------------------------------------------------------ cờ bật: lời gọi
@HAI_GOI
def test_loi_moi_thay_chuoi_cu(monkeypatch, ca, thieu_ba_kien):
    """Lõi nhận bài, hạt giống, các bản dựng M9 của job; bản nó tìm ra thành phương án của job, mang mã riêng
    của lõi mới theo gói, không phải mã của chuỗi cũ."""
    loi = _bat(monkeypatch, LoiGia(tim=lambda lm: thieu_ba_kien(lm, "EP-DBLF")))
    _khong_chay_chuoi_cu(monkeypatch)
    result = _job(monkeypatch, ca)
    de = bai(ca[1], **ca[2])
    assert len(loi.goi) == 1
    goi = loi.goi[0]
    assert goi.seed == chain_seed(goi.bai.seed, 0)
    assert len(goi.built) == 6 and all(r.verdict.valid for r in goi.built)
    assert goi.trong_bo_giu >= 1
    assert (goi.luot, goi.gio) == (chup.SEARCH_EVALS, None)
    assert len(result.placements) == len(de.packages)
    assert result.candidates[0].complete and _ma(result.candidates[0].result) == MA_MOI[ca[0]]


def _tim_khac(ham):
    """Cách tìm của lõi giả: lượt thứ i trả `ham(i, bài)`."""
    dem = iter(range(99))
    return lambda lm: ham(next(dem), lm)


def test_pro_mot_luot_tron_phan_gio(monkeypatch):
    loi = _bat(monkeypatch, LoiGia())
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, PRO, luot=None)
    assert len(loi.goi) == 1 and loi.goi[0].luot is None
    assert 7.0 < loi.goi[0].gio <= 8.0 and not loi.goi[0].toi_khi_du


def test_ultimate_chay_dung_luot_cua_pro_roi_moi_tim_tiep(monkeypatch, ban_m9_dai):
    """Lượt đầu y hệt lượt của PRO (cùng bài, hạt giống, ngân sách, bản dựng); phần giờ còn lại là một lượt khác, từ hạt
    giống khác. Lượt sau tìm ra bản kém hơn thì job vẫn trả bản của lượt đầu: ULTIMATE không kém PRO."""
    lan = {}
    for ca in (PRO, ULTIMATE):
        loi = _bat(monkeypatch, LoiGia(tim=_tim_khac(
            lambda i, lm: ban_m9_dai(lm, "EP-DBLF") if i == 0 else _cut_tail(ban_m9_dai(lm, "EP-DBLF"), 1))))
        _khong_chay_chuoi_cu(monkeypatch)
        lan[ca[0]] = loi.goi, _job(monkeypatch, ca, luot=None)
    (pro,), kq_pro = lan[PRO[0]]
    (dau, sau), kq = lan[ULTIMATE[0]]
    assert dau.seed == pro.seed and len(dau.built) == len(pro.built) == 6
    assert 7.0 < pro.gio <= 8.0 and abs(dau.gio - pro.gio) < 0.1
    assert sau.seed == chain_seed(sau.bai.seed, 5) != dau.seed
    assert 21.0 < sau.gio <= 30.0
    assert len(sau.built) == 1 and len(sau.built[0].placements) == len(kq.placements) == len(kq_pro.placements)
    assert len(kq.placements) == len(bai(ca[1], **ca[2]).packages)


def test_ultimate_loi_khong_hon_ban_dung_san_thi_chuoi_cu_dung_phan_gio_con_lai(monkeypatch, caplog):
    """Bài lớn: hết lượt đầu mà lõi chưa hơn bản dựng M9 nào thì phần giờ còn lại là của chuỗi Lumo Ultimate cũ."""
    loi = _bat(monkeypatch, LoiGia())
    nhan = []

    def tim(self, problem, model, deadline, starts, seed=0, max_evals=None, plan_pool=None, **kw):
        nhan.append((deadline - time.monotonic(), max_evals, plan_pool.best()))
        return next(res for _, res in starts if res is not None), SimpleNamespace(evaluations=5)

    monkeypatch.setattr(lumo_ultimate.LumoUltimate, "search", tim)
    caplog.set_level(logging.INFO, logger=review3_plans.logger.name)
    assert _job(monkeypatch, ULTIMATE, luot=None).candidates
    assert len(loi.goi) == 1 and len(nhan) == 1
    assert nhan[0][1] is None and nhan[0][2] is not None
    assert 21.0 < nhan[0][0] <= 30.0
    assert "lumo-u: một chuỗi 12 lượt" in caplog.text       # 7 lượt của lõi + 5 lượt của chuỗi cũ


def _cac_luot(loi) -> list[tuple]:
    """(hạt giống thứ mấy của bài, phần giờ, có dừng khi đủ kiện không) của từng lượt. Phần giờ quy về mốc ngay trên nó,
    vì giờ chạy của chính test đã trừ vào đó một chút."""
    goc = {chain_seed(loi.goi[0].bai.seed, k): k for k in range(review3_core.LEGS)}
    return [(goc[g.seed], min(moc for moc in (3, 8, 25, 30, 55, 90) if g.gio <= moc), g.toi_khi_du) for g in loi.goi]


def _du_o_luot(luot: int, i: int, res):
    """Bản đủ kiện `res` ở lượt thứ `luot`, bản thiếu hai kiện ở các lượt khác."""
    return res if i == luot else _cut_tail(res, 2)


def _han_90(ca):
    """Cùng bài, với hạn LoadMasterService gửi cho chuyến tới 150 kiện."""
    return (*ca[:2], {**ca[2], "time_limit": 90}, *ca[3:])


@pytest.mark.parametrize("ca, luot", [(PRO, [(0, 8, False), (1, 25, True)]),
                                      (ULTIMATE, [(0, 8, False), (1, 25, True), (3, 55, True), (5, 30, False)])],
                         ids=["pro", "ultimate"])
def test_con_thieu_kien_thi_tim_tiep_toi_tran(monkeypatch, thieu_ba_kien, ca, luot):
    """Lõi giả trả lời ngay nên phần giờ nào cũng tính từ lúc bắt đầu tìm. Lượt của PRO là phần đầu của ULTIMATE."""
    loi = _bat(monkeypatch, LoiGia())
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, _han_90(ca), luot=None)
    assert _cac_luot(loi) == luot


@pytest.mark.parametrize("ca, luot", [(PRO, [(0, 8, False), (1, 25, True), (2, 3, False)]),
                                      (ULTIMATE, [(0, 8, False), (1, 25, True), (2, 3, False), (5, 30, False)])],
                         ids=["pro", "ultimate"])
def test_tim_ra_du_kien_thi_chi_lam_gon_them_mot_quang_ngan(monkeypatch, thieu_ba_kien, ca, luot):
    """Lượt kiên nhẫn đầu tiên xếp đủ: không mở lượt kiên nhẫn nào nữa, và job trả bản đủ kiện đó."""
    loi = _bat(monkeypatch, LoiGia(tim=_tim_khac(lambda i, lm: _du_o_luot(1, i, thieu_ba_kien(lm, "EP-DBLF")))))
    _khong_chay_chuoi_cu(monkeypatch)
    kq = _job(monkeypatch, _han_90(ca), luot=None)
    assert _cac_luot(loi) == luot
    assert len(kq.placements) == len(bai(ca[1], **ca[2]).packages)


def test_ultimate_xep_du_trong_luot_rieng_thi_lam_gon_roi_thoi(monkeypatch, thieu_ba_kien):
    loi = _bat(monkeypatch, LoiGia(tim=_tim_khac(lambda i, lm: _du_o_luot(2, i, thieu_ba_kien(lm, "EP-DBLF")))))
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, _han_90(ULTIMATE), luot=None)
    assert _cac_luot(loi) == [(0, 8, False), (1, 25, True), (3, 55, True), (4, 3, False), (5, 30, False)]


@pytest.mark.parametrize("ca, luot", [(PRO, [(0, 8, False)]), (ULTIMATE, [(0, 8, False), (5, 30, False)])], ids=["pro", "ultimate"])
@pytest.mark.parametrize("vi_sao", ["du_san", "luot_dau_du", "khong_the_du", "khong_hoi_duoc"])
def test_khong_chay_lau_hon_khi_khong_can(monkeypatch, request, caplog, ca, luot, vi_sao):
    """Đã đủ kiện (từ bản dựng hay từ lượt đầu), hay chắc chắn không đủ được: như trước đây."""
    that = request.getfixturevalue("ban_m9_dai" if vi_sao == "du_san" else "thieu_ba_kien")
    loi = _bat(monkeypatch, LoiGia(tim=(lambda lm: that(lm, "EP-DBLF")) if vi_sao in ("du_san", "luot_dau_du") else None,
                                   du_suc=vi_sao != "khong_the_du"))
    if vi_sao == "khong_hoi_duoc":
        monkeypatch.setattr(loi, "may_hold_all", lambda lm: 1 // 0)
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, _han_90(ca), luot=None)
    assert _cac_luot(loi) == luot


@pytest.mark.parametrize("ca, tran", [(PRO, 8.0), (ULTIMATE, 30.0)], ids=["pro", "ultimate"])
def test_tran_bang_phan_gio_thuong_thi_tat_phan_kien_nhan(monkeypatch, thieu_ba_kien, ca, tran):
    monkeypatch.setattr(settings, "R3_PRO_PATIENCE_SEC", 8.0)
    monkeypatch.setattr(settings, "R3_ULTIMATE_PATIENCE_SEC", 30.0)
    loi = _bat(monkeypatch, LoiGia())
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, ca, luot=None)
    assert max(g.gio for g in loi.goi) <= tran


def test_tran_khong_duoi_phan_gio_thuong(monkeypatch):
    monkeypatch.setattr(settings, "R3_PRO_PATIENCE_SEC", 1.0)
    monkeypatch.setattr(settings, "R3_ULTIMATE_PATIENCE_SEC", 1.0)
    assert review3_plans.patience_seconds("sa") == settings.R3_PRO_SEARCH_SEC
    assert review3_plans.patience_seconds("lumo-u") == settings.R3_ULTIMATE_SEARCH_SEC


def test_phan_kien_nhan_nam_trong_han_cua_job(monkeypatch, thieu_ba_kien):
    """Hạn của job ngắn hơn trần: phần kiên nhẫn dừng ở mốc của job, không ở trần của gói."""
    monkeypatch.setattr(settings, "R3_ULTIMATE_PATIENCE_SEC", 500.0)
    loi = _bat(monkeypatch, LoiGia())
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, ULTIMATE, luot=None)
    assert 0.0 < max(g.gio for g in loi.goi) < bai(ULTIMATE[1], **ULTIMATE[2]).time_limit_sec


def test_ultimate_luot_sau_hong_thi_giu_ket_qua_luot_dau(monkeypatch, ban_m9_dai, caplog):
    def tim(i, lm):
        if i:
            raise RuntimeError("hỏng ở lượt sau")
        return ban_m9_dai(lm, "EP-DBLF")

    loi = _bat(monkeypatch, LoiGia(tim=_tim_khac(tim)))
    _khong_chay_chuoi_cu(monkeypatch)
    kq = _job(monkeypatch, ULTIMATE, luot=None)
    assert len(loi.goi) == 2 and "hỏng ở lượt sau" in caplog.text
    assert len(kq.placements) == len(bai(ULTIMATE[1], **ULTIMATE[2]).packages)


def test_ultimate_it_gio_thi_mot_luot(monkeypatch, ban_m9_dai):
    """Phần giờ còn lại sau lượt đầu quá ngắn thì lượt đầu nhận hết, không cắt ra một mẩu vô ích."""
    monkeypatch.setattr(settings, "R3_ULTIMATE_SEARCH_SEC", 8.3)
    loi = _bat(monkeypatch, LoiGia(tim=lambda lm: ban_m9_dai(lm, "EP-DBLF")))
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, ULTIMATE, luot=None)
    assert len(loi.goi) == 1 and 8.0 < loi.goi[0].gio < 8.31


def test_goi_basic_khong_goi_loi_moi(monkeypatch):
    loi = _bat(monkeypatch, LoiGia())
    assert _job(monkeypatch, ("basic", 21, {}, {}, True)).candidates
    assert loi.goi == []


def test_kien_ghim_khong_goi_loi_moi(monkeypatch):
    loi = _bat(monkeypatch, LoiGia())
    monkeypatch.setattr(settings, "METAHEURISTIC_MAX_EVALUATIONS", 4)
    de = bai(24, algorithm="EP_DBLF_GA_AI")
    kien = de.packages[0]
    ghim = PinnedData(package_id=kien.id, pos_x=0, pos_y=0, pos_z=0, rotation_type=0)
    result = OptimizationClient(engine_url="").solve_candidates(de.model_copy(update={"pinned": [ghim]}))
    assert loi.goi == []
    assert [p for p in result.placements if str(p.package_id) == str(kien.id) and (p.x, p.y, p.z) == (0, 0, 0)]


def test_phan_thu_xe_nho_hon_giu_chuoi_cu(monkeypatch):
    """`smaller_vehicle` gọi thẳng `run_chain`: phần đó chưa đổi sang lõi mới."""
    loi = _bat(monkeypatch, LoiGia())
    de = bai(24)
    client = OptimizationClient(engine_url="")
    built = lmai_builder.build_layouts(de, client, time.monotonic() + 60)
    meta = review3_plans.run_chain(de, client, built, time.monotonic() + 60, "lumo-u", max_evals=3)
    assert loi.goi == [] and meta.tried == [PlanAlgorithm.LUMO_ULTIMATE.value]


# ------------------------------------------------------------------------------------------- mã thuật toán của phương án
def _chuoi(monkeypatch, ca, cach_xep):
    """Chuỗi cũ giả của gói `ca`: đưa `cach_xep(bài)` vào bộ giữ phương án."""
    def tim(lm, pool):
        res = cach_xep(lm)
        r3_plan.pool_add_result(pool, res)
        return res, SimpleNamespace(evaluations=5)

    monkeypatch.setattr(lm_sa, "anneal", lambda lm, model, deadline, plan_pool=None, **kw: (
        lambda kq: (kq[0], None, kq[1]))(tim(lm, plan_pool)))
    monkeypatch.setattr(lumo_ultimate.LumoUltimate, "search",
                        lambda self, lm, model, deadline, starts, plan_pool=None, **kw: tim(lm, plan_pool))


def _chay_chuoi(ca, luot: int | None = 3):
    """Bước tìm kiếm của gói `ca`, gọi như job gọi."""
    de = bai(ca[1], **ca[2])
    client = OptimizationClient(engine_url="")
    built = lmai_builder.build_layouts(de, client, time.monotonic() + 60)
    ten = "lmai_sa" if ca is PRO else "lmai_ultimate"
    return importlib.import_module(f"app.service.optimize.{ten}").run_review3_chain(
        de, client, built, time.monotonic() + 60, max_evals=luot)


def _lui_vao(res, cm: float):
    """`res` với cả khối hàng lùi về phía cửa `cm`: một cách xếp khác, kém gọn hơn."""
    dat = [dataclasses.replace(p, x=p.x + cm) for p in res.placements]
    return dataclasses.replace(res, placements=dat, verdict=final_checks(res.problem, dat))


@HAI_GOI
def test_co_tat_thi_ma_ghi_ra_nhu_truoc(monkeypatch, ca, thieu_ba_kien):
    monkeypatch.setattr(settings, "PACKING_LOI_MOI", False)
    _chuoi(monkeypatch, ca, lambda lm: thieu_ba_kien(lm, "EP-DBLF"))
    meta = _chay_chuoi(ca)
    assert [_ma(x) for x in meta.layouts] == [MA_CU[ca[0]]]
    assert meta.tried == [MA_CU[ca[0]]] and meta.evaluations == {MA_CU[ca[0]]: 5}


@HAI_GOI
def test_loi_khong_chay_duoc_thi_ma_la_cua_chuoi_cu(monkeypatch, ca, thieu_ba_kien):
    """Cờ bật nhưng lõi hỏng: cách xếp do chuỗi cũ tìm ra nên mang mã cũ."""
    _bat(monkeypatch, LoiGia(loi=RuntimeError("hỏng")))
    _chuoi(monkeypatch, ca, lambda lm: thieu_ba_kien(lm, "EP-DBLF"))
    meta = _chay_chuoi(ca)
    assert [_ma(x) for x in meta.layouts] == [MA_CU[ca[0]]]
    assert meta.tried == [MA_CU[ca[0]]] and meta.evaluations == {MA_CU[ca[0]]: 5}


@HAI_GOI
def test_loi_moi_chay_thi_chi_ghi_ma_moi(monkeypatch, ca, thieu_ba_kien):
    _bat(monkeypatch, LoiGia(tim=lambda lm: thieu_ba_kien(lm, "EP-DBLF")))
    _khong_chay_chuoi_cu(monkeypatch)
    meta = _chay_chuoi(ca)
    assert [_ma(x) for x in meta.layouts] == [MA_MOI[ca[0]]]
    assert meta.tried == [MA_MOI[ca[0]]] and meta.evaluations == {MA_MOI[ca[0]]: 7}


def test_ultimate_nhuong_chuoi_cu_thi_moi_cach_xep_mang_ma_cua_noi_tim_ra(monkeypatch):
    """Lõi không hơn bản M9 nên chuỗi cũ chạy nốt: cách xếp của lõi còn trong bộ giữ mang mã mới, của chuỗi cũ mang mã cũ."""
    that = lmai_builder._build
    monkeypatch.setattr(lmai_builder, "_build", lambda lm, name: that(lm, "EP-DBLF"))
    monkeypatch.setenv("LMAI_TIM_DON", "0")
    _bat(monkeypatch, LoiGia(tim=lambda lm: _lui_vao(that(lm, "EP-DBLF"), 2.0)))
    _chuoi(monkeypatch, ULTIMATE, lambda lm: _lui_vao(that(lm, "EP-DBLF"), 4.0))
    meta = _chay_chuoi(ULTIMATE, luot=None)
    theo_cho = {round(min(p.x for p in x.placements), 1): _ma(x) for x in meta.layouts}
    assert theo_cho == {2.0: "LUMO_ULTIMATE_V2", 4.0: "LUMO_ULTIMATE"}
    assert meta.tried == ["LUMO_ULTIMATE_V2", "LUMO_ULTIMATE"]
    assert meta.evaluations == {"LUMO_ULTIMATE_V2": 7, "LUMO_ULTIMATE": 5}


def test_ma_moi_vua_cot_va_khong_doi_quyen_chay():
    """Mã mới chỉ nói phương án đến từ đâu: vừa cột load_plans.algorithm_name, và danh sách được chạy của gói giữ nguyên."""
    from app.entity.optimization.load_plan import LoadPlan
    from app.service.optimize.algorithm_tier_service import AlgorithmTierService

    dai = LoadPlan.__table__.c.algorithm_name.type.length
    assert all(PlanAlgorithm(ma).value == ma and len(ma) <= dai for ma in MA_MOI.values())
    assert AlgorithmTierService.plan_algorithms_for("EP_DBLF_GA") == ["EP_DBLF", "SA"]
    assert not set(MA_MOI.values()) & set(AlgorithmTierService.plan_algorithms_for("EP_DBLF_GA_AI"))


# ------------------------------------------------------------------------------------- phương án qua luật của service
@HAI_GOI
def test_phuong_an_sai_cua_loi_bi_bo_va_co_log(monkeypatch, ca, thieu_ba_kien, caplog):
    """Lõi đưa ra một phương án đủ kiện nhưng có hai kiện chồng nhau (và tự nhận là hợp lệ): luật của service phải bỏ,
    job trả phương án của bộ dựng như gói BASIC."""
    def sai(lm):
        res = thieu_ba_kien(lm, "EP-DBLF")
        cuoi = res.placements[-1]
        chong = dataclasses.replace(cuoi, x=0.0, y=0.0, z=0.0)
        return dataclasses.replace(res, placements=[*res.placements[:-1], chong])

    basic = _job(monkeypatch, (ca[0], ca[1], {k: v for k, v in ca[2].items() if k != "algorithm"}, {}, True))
    _bat(monkeypatch, LoiGia(tim=sai))
    _khong_chay_chuoi_cu(monkeypatch)
    with caplog.at_level(logging.WARNING):
        result = _job(monkeypatch, ca)
    assert "bỏ cách xếp vì luật của service từ chối" in caplog.text
    assert all(_ma(c.result) == PlanAlgorithm.EP_DBLF.value for c in result.candidates)
    assert len(result.placements) == len(basic.placements)


@pytest.mark.parametrize("tu_choi, dong", [
    ((2, 0), ["trọng tài từ chối 2 cách xếp của lõi"]), ((0, 3), ["trọng tài từ chối 3 bản dựng đưa sẵn"]), ((0, 0), [])])
def test_trong_tai_tu_choi_thi_co_canh_bao(monkeypatch, caplog, tu_choi, dong):
    """Trọng tài bác một cách xếp của lõi là lỗi của lõi: job vẫn xong nhưng nhật ký phải nói."""
    _bat(monkeypatch, LoiGia(tu_choi=tu_choi))
    with caplog.at_level(logging.WARNING):
        assert _job(monkeypatch, PRO).candidates
    assert [r.getMessage().split(": ", 1)[1] for r in caplog.records if "trọng tài từ chối" in r.getMessage()] == dong


@HAI_GOI
def test_phuong_an_cua_loi_qua_buoc_don_nen(monkeypatch, ca, thieu_ba_kien):
    """Phương án tốt nhất của lõi, không phải bản dựng nào của M9, đi tiếp qua bước dồn nén sau chuỗi như chuỗi cũ; bản
    dồn nén tốt hơn thành phương án của job."""
    tim, dua_vao = [], []

    def cua_loi(lm):
        tim.append(_cut_tail(thieu_ba_kien(lm, "EP-DBLF"), 1))
        return tim[-1]

    def don(res, *a, **kw):
        dua_vao.append(res)
        return thieu_ba_kien(res.problem, "EP-DBLF"), {}

    _bat(monkeypatch, LoiGia(tim=cua_loi))
    monkeypatch.setenv("LMAI_TIM_DON", "1")
    monkeypatch.setattr(r3_plan, "improve_result", don)
    result = _job(monkeypatch, ca)
    assert len(tim) == 1 and [_khoa_cho(r) for r in dua_vao] == [_khoa_cho(tim[0])]
    assert len(result.placements) == len(tim[0].placements) + 1


def _khoa_cho(res):
    return sorted((p.package_id, p.x, p.y, p.z) for p in res.placements)


# ------------------------------------------------------------------------------------------- đường lùi về chuỗi cũ
def _nhu_cu(monkeypatch, ca):
    with monkeypatch.context() as mp:
        mp.setattr(settings, "PACKING_LOI_MOI", False)
        return chup.dump(_job(mp, ca))


@HAI_GOI
def test_loi_hong_thi_chay_chuoi_cu(monkeypatch, ca, caplog):
    cu = _nhu_cu(monkeypatch, ca)
    loi = _bat(monkeypatch, LoiGia(loi=RuntimeError("hỏng giữa chừng")))
    with caplog.at_level(logging.WARNING):
        moi = chup.dump(_job(monkeypatch, ca))
    assert len(loi.goi) == 1
    assert "Lõi xếp mới hỏng (RuntimeError: hỏng giữa chừng)" in caplog.text
    assert moi == cu


@HAI_GOI
def test_loi_khong_nhan_du_lieu_thi_chay_chuoi_cu(monkeypatch, ca, caplog):
    cu = _nhu_cu(monkeypatch, ca)
    _bat(monkeypatch, LoiGia(du_lieu_sai=["INVALID_PACKAGE_DATA"]))
    with caplog.at_level(logging.WARNING):
        moi = chup.dump(_job(monkeypatch, ca))
    assert "INVALID_PACKAGE_DATA" in caplog.text
    assert moi == cu


@HAI_GOI
def test_thieu_numba_thi_chay_chuoi_cu(monkeypatch, ca, caplog):
    cu = _nhu_cu(monkeypatch, ca)
    monkeypatch.setitem(sys.modules, "numba", None)           # `import numba` ném ImportError
    for ten in ("r3_core", "r3_core_kernel", "r3_core_model"):
        monkeypatch.delitem(sys.modules, f"app.ml.lmai.{ten}", raising=False)
        monkeypatch.delattr(lmai, ten, raising=False)
    monkeypatch.setattr(settings, "PACKING_LOI_MOI", True)
    with caplog.at_level(logging.WARNING):
        assert review3_core.wait_ready(60) is False
        moi = chup.dump(_job(monkeypatch, ca))
    assert "Lõi xếp mới không dùng được" in caplog.text and "numba" in caplog.text
    assert "Lõi xếp mới chưa dùng được" in caplog.text
    assert moi == cu


def test_dong_log_cua_loi_hien_ra_khi_chay_bang_uvicorn():
    """Uvicorn chỉ mở mức INFO cho logger của nó: dùng logger khác thì dòng "đã biên dịch xong" không ai thấy."""
    ma = ("import logging.config, uvicorn.config; logging.config.dictConfig(uvicorn.config.LOGGING_CONFIG); "
          "from app.service.optimize import review3_core; review3_core.logger.info('dong-thu')")
    r = subprocess.run([sys.executable, "-X", "utf8", "-c", ma], capture_output=True, text=True, encoding="utf-8",
                       cwd=Path(__file__).resolve().parents[1])
    assert r.returncode == 0, r.stderr
    assert "dong-thu" in r.stderr


def test_chua_bien_dich_xong_thi_job_khong_cho(monkeypatch, caplog):
    cu = _nhu_cu(monkeypatch, PRO)
    xong = threading.Event()
    loi = LoiGia()
    loi.warm_up = lambda: xong.wait(60)
    _bat(monkeypatch, loi, san_sang=False)
    try:
        review3_core.start_warm_up()                          # dịch vụ khởi động
        with caplog.at_level(logging.WARNING):
            assert chup.dump(_job(monkeypatch, PRO)) == cu    # job tới khi còn đang biên dịch
        assert loi.goi == [] and "chưa biên dịch xong" in caplog.text
    finally:
        xong.set()
    assert review3_core.wait_ready(10)
    _job(monkeypatch, PRO)
    assert len(loi.goi) == 1


@pytest.mark.parametrize("han, con_lai", [(60.0, 1.0), (0.0, 0.7)], ids=["con-gio", "sat-han-cua-job"])
def test_loi_hong_muon_thi_chuoi_cu_co_du_phan_gio_nhung_khong_qua_han_job(monkeypatch, han, con_lai):
    """Lõi chạy 0,3 giây rồi hỏng. Chuỗi cũ nhận lại trọn phần giờ của gói (1 giây), trừ khi hạn của job tới trước."""
    monkeypatch.setattr(settings, "R3_PRO_SEARCH_SEC", 1.0)
    _bat(monkeypatch, LoiGia(loi=RuntimeError("hỏng muộn"), cham=0.3))
    nhan = []

    def anneal(problem, model, deadline, starts=None, plan_pool=None, **kw):
        nhan.append(deadline - time.monotonic())
        return next(res for _, res in starts if res is not None), None, SimpleNamespace(evaluations=1)

    monkeypatch.setattr(lm_sa, "anneal", anneal)
    monkeypatch.setenv("LMAI_TIM_DON", "0")
    de = bai(24)
    client = OptimizationClient(engine_url="")
    built = lmai_builder.build_layouts(de, client, time.monotonic() + 60)
    giu = review3_plans.CHAIN_CHECKS * review3_plans.CHECK_MARGIN * max(built.check_sec, 0.5)
    from app.service.optimize import lmai_sa

    lmai_sa.run_review3_chain(de, client, built, time.monotonic() + giu + 1.0 + han)
    assert len(nhan) == 1 and con_lai - 0.15 <= nhan[0] <= con_lai + 0.01


@pytest.mark.parametrize("ten", ["lmai_sa", "lmai_ultimate"])
def test_loi_hong_khi_da_qua_phan_gio_thi_chuoi_cu_van_tra_ket_qua(monkeypatch, ten):
    """Lõi hỏng khi phần giờ của chuỗi đã hết hẳn: chuỗi cũ thật nhận một mốc đã qua và phải trả về ngay, không ném."""
    _bat(monkeypatch, LoiGia(loi=RuntimeError("hỏng muộn"), cham=0.9))
    monkeypatch.setenv("LMAI_TIM_DON", "0")
    de = bai(24)
    client = OptimizationClient(engine_url="")
    built = lmai_builder.build_layouts(de, client, time.monotonic() + 60)
    giu = review3_plans.CHAIN_CHECKS * review3_plans.CHECK_MARGIN * max(built.check_sec, 0.5)
    t0 = time.monotonic()
    out = importlib.import_module(f"app.service.optimize.{ten}").run_review3_chain(de, client, built, t0 + giu + 0.7)
    assert out.layouts == [] or all(x.placements for x in out.layouts)
    assert time.monotonic() - t0 < giu + 0.7


# ------------------------------------------------------------------------------------------------------ biên dịch mồi
def test_bien_dich_mot_lan_cho_moi_tien_trinh(monkeypatch):
    loi = _bat(monkeypatch, LoiGia(), san_sang=False)
    luong = [threading.Thread(target=review3_core.start_warm_up) for _ in range(8)]
    for t in luong:
        t.start()
    for t in luong:
        t.join()
    assert review3_core.wait_ready(10)
    assert loi.bien_dich == 1


def test_dich_vu_khoi_dong_thi_bien_dich_moi(monkeypatch):
    from app import main
    from app.service.optimize import parallel_pool, pending_job_recovery

    async def no_recovery(_runner):
        await asyncio.sleep(3600)

    goi = []
    monkeypatch.setattr(pending_job_recovery, "recovery_loop", no_recovery)
    monkeypatch.setattr(parallel_pool, "start_warm_up", lambda: None)
    monkeypatch.setattr(parallel_pool, "shutdown", lambda: None)
    monkeypatch.setattr(review3_core, "start_warm_up", lambda: goi.append("mồi"))

    async def run():
        async with main.lifespan(main.app):
            goi.append("chạy")

    asyncio.run(run())
    assert goi == ["mồi", "chạy"]


# ----------------------------------------------------------------------------------------------------------- lõi thật
class LoiNhieuLuot(LoiGia):
    """Lõi giả theo hạt giống: `theo[seed](bài)` là phương án (hoặc lỗi) của lượt đó. `cung_luc`: mỗi lượt chờ đủ chừng ấy lượt
    cùng vào mới trả, nên chạy lần lượt là hỏng."""

    def __init__(self, theo=None, cung_luc: int = 1):
        super().__init__()
        self.theo, self.cong = theo or {}, threading.Barrier(cung_luc)
        self.bo_giu = []

    def solve_core(self, problem, time_limit_s, seed=0, max_evals=None, pool=None, built=None, board=None, until_full=False):
        self.cong.wait(5)
        self.bo_giu.append(pool)
        tim = self.theo.get(seed)
        if tim is not None:
            r3_plan.pool_add_result(pool, tim(problem))
        return super().solve_core(problem, time_limit_s, seed, max_evals, pool, built, board, until_full)


def _hong(_lm):
    raise RuntimeError("lượt này hỏng")


def _lm_seed(monkeypatch, ca):
    """Hạt giống của bài lmai mà job `ca` dựng ra."""
    loi = LoiGia()
    with monkeypatch.context() as mp:
        _bat(mp, loi)
        mp.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 1)
        _job(mp, ca)
    return loi.goi[0].bai.seed


def test_so_luot_song_song_mac_dinh_la_mot():
    assert Settings.model_fields["PACKING_LOI_MOI_SO_LUOT"].default == 1


def test_nhieu_luot_chay_cung_luc_moi_luot_mot_hat_giong_va_mot_bo_giu(monkeypatch):
    monkeypatch.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 4)
    loi = _bat(monkeypatch, LoiNhieuLuot(cung_luc=4))
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, PRO, luot=None)
    assert loi.cong.broken is False
    assert len({g.seed for g in loi.goi}) == 4 and chain_seed(loi.goi[0].bai.seed, 0) == min(g.seed for g in loi.goi)
    assert all(7.0 < g.gio <= 8.0 for g in loi.goi)             # cùng phần giờ, không chia nhỏ
    assert len({id(b) for b in loi.bo_giu}) == 4                # bộ giữ không an toàn luồng: không lượt nào dùng chung
    bang = [g.bang for g in loi.goi]                            # cách dựng tốt nhất thì trao nhau qua đúng một bảng
    assert isinstance(bang[0], LoiGia.Board) and all(b is bang[0] for b in bang)


def test_moi_job_mot_bang_rieng(monkeypatch):
    monkeypatch.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 2)
    loi = _bat(monkeypatch, LoiNhieuLuot())
    _khong_chay_chuoi_cu(monkeypatch)
    for _ in range(2):
        _job(monkeypatch, PRO, luot=None)
    assert len({id(g.bang) for g in loi.goi}) == 2


LOI_NGOAI = pytest.mark.parametrize("kieu_loi", [RuntimeError, MemoryError, OSError])


@LOI_NGOAI
@pytest.mark.parametrize("cho_hong", ["bang", "luong"])
def test_khong_tao_duoc_bang_hay_luong_thi_van_chay_loi(monkeypatch, caplog, cho_hong, kieu_loi):
    """Chỗ hỏng nằm ngoài lõi: job vẫn chạy ít nhất một lượt của lõi và trả lại đủ luồng phụ đã xin."""
    monkeypatch.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 3)
    loi = _bat(monkeypatch, LoiNhieuLuot())
    _khong_chay_chuoi_cu(monkeypatch)

    def hong(*_a, **_kw):
        raise kieu_loi("can't start new thread")
    if cho_hong == "bang":
        monkeypatch.setattr(loi, "Board", hong, raising=False)
    else:
        that = threading.Thread.start
        monkeypatch.setattr(threading.Thread, "start",
                            lambda t: hong() if t.name.startswith("loi-xep-moi-luot") else that(t))
    with caplog.at_level(logging.WARNING):
        _job(monkeypatch, PRO, luot=None)
    assert len(loi.goi) == (3 if cho_hong == "bang" else 1)
    assert review3_core._extra_busy == 0
    assert "can't start new thread" in caplog.text


@LOI_NGOAI
@pytest.mark.parametrize("cho_hong, so_luot", [("chia", 1), ("gop", 3)])
def test_bo_giu_cua_luot_phu_hong_thi_van_co_luot_dau(monkeypatch, caplog, cho_hong, so_luot, kieu_loi):
    """Hỏng lúc chia bộ giữ cho lượt phụ thì chỉ còn lượt đầu; hỏng lúc gộp thì mất phần của lượt phụ. Không lỗi nào lọt ra job."""
    monkeypatch.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 3)
    loi = _bat(monkeypatch, LoiGia())
    dem: dict[int, int] = {}

    class BoGiu(r3_plan.PlanPool):
        def kept(self):
            dem[id(self)] = lan = dem.get(id(self), 0) + 1      # lõi giả đọc một lần, `_legs` đọc một lần
            if lan == 1 and self is pool and cho_hong == "chia" or lan == 2 and self is not pool and cho_hong == "gop":
                raise kieu_loi("hết chỗ")
            return super().kept()

    pool = BoGiu()
    de = SimpleNamespace(packages=[])
    with caplog.at_level(logging.WARNING):
        assert review3_core._legs(de, [], pool, time.monotonic() + 5, [1, 2, 3], None) >= 7
    assert len(loi.goi) == so_luot and loi.goi[-1 if so_luot == 1 else 0].bai is de
    assert review3_core._extra_busy == 0 and "hết chỗ" in caplog.text


def test_mot_luot_thi_khong_co_bang(monkeypatch):
    loi = _bat(monkeypatch, LoiGia())
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, PRO, luot=None)
    assert [g.bang for g in loi.goi] == [None]


@pytest.mark.parametrize("trung", [0, 2])
def test_nhieu_luot_lay_ban_xep_duoc_nhieu_kien_nhat(monkeypatch, thieu_ba_kien, trung):
    """Chỉ một lượt xếp đủ kiện thì job trả bản đủ kiện, lượt đó đứng ở đâu cũng vậy."""
    monkeypatch.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 3)
    du = lambda lm: thieu_ba_kien(lm, "EP-DBLF")
    thieu = lambda lm: _cut_tail(thieu_ba_kien(lm, "EP-DBLF"), 1)
    lm_seed = _lm_seed(monkeypatch, ULTIMATE)
    loi = _bat(monkeypatch, LoiNhieuLuot({chain_seed(lm_seed, review3_core.LEGS * k): du if k == trung else thieu for k in range(3)}, 3))
    _khong_chay_chuoi_cu(monkeypatch)
    kq = _job(monkeypatch, ULTIMATE, luot=None)
    assert len(loi.goi) == 6            # ba lượt cùng lúc của PRO đã đủ kiện, rồi ba lượt của phần riêng
    assert len(kq.placements) == len(bai(ULTIMATE[1], **ULTIMATE[2]).packages)


def test_mot_luot_hong_thi_lay_cac_luot_con_lai(monkeypatch, thieu_ba_kien, caplog):
    monkeypatch.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 3)
    lm_seed = _lm_seed(monkeypatch, ULTIMATE)
    _bat(monkeypatch, LoiNhieuLuot({chain_seed(lm_seed, 0): _hong, chain_seed(lm_seed, 2 * review3_core.LEGS): lambda lm: thieu_ba_kien(lm, "EP-DBLF")}))
    _khong_chay_chuoi_cu(monkeypatch)
    kq = _job(monkeypatch, ULTIMATE, luot=None)
    assert "lượt này hỏng" in caplog.text
    assert len(kq.placements) == len(bai(ULTIMATE[1], **ULTIMATE[2]).packages)
    assert review3_core._extra_busy == 0


def test_moi_luot_deu_hong_thi_chay_chuoi_cu(monkeypatch):
    monkeypatch.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 3)
    loi = _bat(monkeypatch, LoiGia(loi=RuntimeError("hỏng")))
    da_chay = []
    that = lm_sa.anneal
    monkeypatch.setattr(lm_sa, "anneal", lambda *a, **kw: da_chay.append(1) or that(*a, **kw))
    assert _job(monkeypatch, PRO).candidates
    assert len(loi.goi) == 3 and da_chay == [1] and review3_core._extra_busy == 0


@pytest.mark.parametrize("dang_ban, so_luot", [(0, 4), (2, 2), (3, 1)])
def test_moi_job_cong_lai_khong_qua_so_luong_da_dat(monkeypatch, dang_ban, so_luot):
    """Job khác đang giữ `dang_ban` luồng phụ thì job này chỉ xin phần còn lại; lượt đầu luôn được chạy, không phải chờ."""
    monkeypatch.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 4)
    monkeypatch.setattr(review3_core, "_extra_busy", dang_ban)
    loi = _bat(monkeypatch, LoiGia())
    _khong_chay_chuoi_cu(monkeypatch)
    _job(monkeypatch, PRO, luot=None)
    assert len(loi.goi) == so_luot and review3_core._extra_busy == dang_ban


@pytest.fixture(scope="module")
def da_bien_dich():
    """Lõi thật, biên dịch một lần cho cả file (khoảng một phút khi thư mục cache còn trống)."""
    from app.ml.lmai import r3_core

    r3_core.warm_up()
    return r3_core


@pytest.fixture
def loi_that(monkeypatch, da_bien_dich):
    monkeypatch.setattr(settings, "PACKING_LOI_MOI", True)
    assert review3_core.wait_ready(60)
    _khong_chay_chuoi_cu(monkeypatch)
    return da_bien_dich


def _khoa(de, result):
    return min(r3_plan.compare_key(review3_plans.view(de, c.result)) for c in result.candidates)


BAI_THAT = [(24, {}), (26, {}), (31, {"n": 30, "stops": 4}), (32, {"n": 24, "stops": 1}), (33, {"n": 26, "axles": False}),
            (34, {"n": 34, "stops": 2, "extras": True}), (35, {"n": 40, "stops": 5}), (36, {"n": 12, "stops": 3})]


@pytest.mark.parametrize("goi", ["EP_DBLF_GA", "EP_DBLF_GA_AI"], ids=["pro", "ultimate"])
@pytest.mark.parametrize("seed, kw", BAI_THAT, ids=[str(s) for s, _ in BAI_THAT])
def test_loi_that_khong_kem_basic_va_qua_het_luat(monkeypatch, loi_that, caplog, goi, seed, kw):
    de = bai(seed, algorithm=goi, **kw)
    basic = _job(monkeypatch, ("basic", seed, kw, {}, True))
    with caplog.at_level(logging.INFO):
        result = _job(monkeypatch, ("goi", seed, {**kw, "algorithm": goi}, {}, True), luot=120)
    assert "Lõi xếp mới: 1" in caplog.text                     # lõi đã chạy đủ số lượt…
    assert "từ chối" not in caplog.text                        # …và không phương án nào bị trọng tài hay service bác
    assert _khoa(de, result) <= _khoa(bai(seed, **kw), basic)


@HAI_GOI
def test_loi_that_cung_hat_giong_cung_ket_qua(monkeypatch, loi_that, ca):
    assert chup.dump(_job(monkeypatch, ca, luot=60)) == chup.dump(_job(monkeypatch, ca, luot=60))


def test_loi_that_dung_dung_ngan_sach(monkeypatch, loi_that):
    monkeypatch.setattr(settings, "R3_PRO_SEARCH_SEC", 1.5)
    gio = []
    that = review3_core.search

    def do(*a, **kw):
        t0 = time.monotonic()
        out = that(*a, **kw)
        gio.append(time.monotonic() - t0)
        return out

    monkeypatch.setattr(review3_core, "search", do)
    assert _job(monkeypatch, ("pro", 35, {"n": 40, "stops": 5, "algorithm": "EP_DBLF_GA"}, {}, True), luot=None).candidates
    assert len(gio) == 1 and gio[0] <= 1.5 + 0.5


@HAI_GOI
def test_loi_that_nhieu_luot_tat_dinh_va_khong_kem_mot_luot(monkeypatch, loi_that, ca):
    de = bai(ca[1], **ca[2])
    mot = _job(monkeypatch, ca, luot=60)
    monkeypatch.setattr(settings, "PACKING_LOI_MOI_SO_LUOT", 3)
    nhieu = _job(monkeypatch, ca, luot=60)
    assert _khoa(de, nhieu) <= _khoa(de, mot)
    assert chup.dump(nhieu) == chup.dump(_job(monkeypatch, ca, luot=60))


def _bai_lmai(seed: int, **kw):
    return lmai_builder.build_layouts(bai(seed, **kw), OptimizationClient(engine_url=""), time.monotonic() + 60).lm_problem


def test_loi_that_diem_ap_sat_khong_tran_so_tren_luoi_min(loi_that):
    """Lưới 0,01 cm, kiện giữa áp trọn hai kiện cùng đầu cùng nóc: mỗi mặt hông tính hai lần vào `even`, tổng quá 31 bit thì ra số âm."""
    import numpy as np
    from app.ml.lmai.problem import Package, Problem, Stop, Vehicle

    xe = Vehicle(inner_l=400, inner_w=150, inner_h=200, max_payload_kg=900, door_w=150, door_h=200)
    de = Problem(xe, [Package(id=f"K{i}", l=399.99, w=50, h=200, weight=10.0, stop_index=1) for i in range(3)],
                 [Stop(id="1", sequence=1)], physics_v2=True, review3=True)
    enc = loi_that.M.encode(de)
    P, so = enc.P, np.int32
    assert enc.scale == 100
    dai, cao = 39999, 20000
    B = np.zeros((8, 2), so)
    B[1], B[2], B[3], B[5] = dai, (0, 10000), (5000, 15000), cao
    ap, bang, _ = loi_that.K.sides(B, 2, so(0), so(dai), so(5000), so(10000), so(0), so(cao), so(P.near), so(P.tz), so(P.sh))
    hong = (dai >> P.sh) * (cao >> P.sh)
    assert (int(ap), int(bang)) == (2 * hong, 4 * hong)


@pytest.mark.parametrize("seed", [1, 2, 3])
def test_loi_that_du_kien_luon_hon_thieu_mot_cay_hang_dai(loi_that, seed):
    """Bốn thùng vừa khít mặt cắt xe: bịt kín vách trước thì hàng chỉ dài 40 cm nhưng cây hàng 580 cm hết chỗ nằm.
    Hàng ngắn hơn không được đổi lấy một kiện bị bỏ lại, nên cách lõi đang giữ luôn phải là cách đủ kiện."""
    from app.ml.lmai import r3_core_kernel as K
    from app.ml.lmai.problem import Package, Problem, Stop, Vehicle

    xe = Vehicle(inner_l=600, inner_w=200, inner_h=200, max_payload_kg=5000, door_w=200, door_h=200)
    thung = [Package(id=f"T{i}", l=40, w=100, h=100, weight=100.0, stop_index=1) for i in range(4)]
    cay = Package(id="CAY", l=580, w=5, h=5, weight=8.0, stop_index=1)
    de = Problem(xe, thung + [cay], [Stop(id="1", sequence=1)], physics_v2=True, review3=True)
    giu = []
    that = loi_that._Job.result

    def ghi(job, *a):
        giu.append(int(job.H.count[K.BEST]))
        return that(job, *a)

    with pytest.MonkeyPatch.context() as mp:
        mp.setattr(loi_that._Job, "result", ghi)
        res = loi_that.solve_core(de, None, seed=seed, max_evals=400)
    assert giu == [5]
    assert res.unplaced == [] and res.valid


def test_loi_that_dung_ngay_khi_du_kien(loi_that):
    """`until_full`: dừng ở lượt đầu tiên xếp đủ, không dùng hết ngân sách; cùng hạt giống thì cùng kết quả."""
    lm = _bai_lmai(24)
    mot, hai = (loi_that.solve_core(lm, None, seed=3, max_evals=400, until_full=True) for _ in range(2))
    assert mot.stats["stop"] == "full" and mot.evals < 400 and len(mot.placements) == len(lm.packages)
    assert (mot.evals, mot.placements) == (hai.evals, hai.placements)
    assert loi_that.solve_core(lm, None, seed=3, max_evals=400).stats["stop"] == "evals"


def test_loi_that_chua_du_kien_thi_dung_het_ngan_sach(loi_that):
    lm = _bai_lmai(24)
    nang = dataclasses.replace(lm, vehicle=dataclasses.replace(lm.vehicle, max_payload_kg=sum(p.weight for p in lm.packages) / 2))
    mot, hai = (loi_that.solve_core(nang, None, seed=3, max_evals=400, until_full=True) for _ in range(2))
    assert mot.stats["stop"] == "evals" and 0 < len(mot.placements) < len(lm.packages)
    assert (mot.evals, mot.placements) == (hai.evals, hai.placements)


def test_loi_that_biet_bai_chac_chan_khong_xep_du(loi_that):
    lm = _bai_lmai(24)
    v = lm.vehicle
    assert loi_that.may_hold_all(lm)
    for xe in ({"max_payload_kg": sum(p.weight for p in lm.packages) - 1}, {"inner_l": v.inner_l / 20},
               {"door_w": 1.0}):
        assert not loi_that.may_hold_all(dataclasses.replace(lm, vehicle=dataclasses.replace(v, **xe))), xe
