"""Ảnh chụp "trước" cho Review 3 giai đoạn 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 9): kết quả đường cũ (cờ PACKING_REVIEW3 tắt)
của các chỗ giai đoạn 3 đụng tới — chọn A / B / C, điểm J, lý do đặt, lớp bọc SA / Lumo Ultimate, nhánh EP dự phòng.

Chụp đủ JSON của kết quả (mọi trường, kể cả `plan_score`, `reason_codes`) trừ `computation_ms` (đồng hồ), số thực làm
tròn 4 chữ số. Tìm kiếm chạy theo số lượt (`max_evals`) để tất định.

Ghi lại ảnh (chỉ khi cố ý đổi đường cũ):
    python -m tests.review3_gd3_chup tests/fixtures/review3_gd3_truoc.json
"""
from __future__ import annotations

import functools
import json
import sys

from tests.review3_bai import bai

SEARCH_EVALS = 10

J = {"PHYSICS_RULES_V2": True, "PLAN_SCORE_J": True}

# (tên, hạt giống, tham số bai(), cờ settings, bộ dựng lmai bật)
CASES = [
    ("basic-v1", 21, {}, {}, True),
    ("basic-j", 22, {"extras": True}, J, True),
    ("basic-j-chat", 23, {"n": 30}, J, True),
    ("pro-v1", 24, {"algorithm": "EP_DBLF_GA"}, {}, True),
    ("pro-j", 25, {"algorithm": "EP_DBLF_GA", "extras": True}, J, True),
    ("ultimate-j", 26, {"algorithm": "EP_DBLF_GA_AI"}, J, True),
    ("ep-du-phong-j", 27, {}, J, False),
    ("pro-ep-du-phong", 28, {"algorithm": "EP_DBLF_GA"}, {"METAHEURISTIC_MAX_EVALUATIONS": 8,
                                                         "METAHEURISTIC_TIME_BUDGET_SEC": 60.0}, False),
]


def _norm(value):
    if isinstance(value, float):
        return round(value, 4)
    if isinstance(value, dict):
        return {k: _norm(v) for k, v in value.items() if k != "computation_ms"}
    if isinstance(value, list):
        return [_norm(v) for v in value]
    return value


def dump(result) -> dict:
    """JSON đầy đủ của một kết quả (trường `candidates` bị exclude khỏi JSON nên chụp riêng)."""
    out = _norm(json.loads(result.model_dump_json()))
    out["candidates"] = [
        {"label": c.label, "objective": c.objective, "profile": c.profile, "duplicate_of": c.duplicate_of,
         "json_keys": sorted(json.loads(c.model_dump_json()).keys()),
         "result": _norm(json.loads(c.result.model_dump_json()))}
        for c in result.candidates
    ]
    return out


def patch_search(monkeypatch, evals: int = SEARCH_EVALS):
    """Chuỗi SA lmai / Lumo Ultimate dừng theo số lượt (tất định)."""
    from app.service.optimize import lmai_sa, lmai_ultimate

    monkeypatch.setattr(lmai_sa, "run_lmai_sa", functools.partial(lmai_sa.run_lmai_sa, max_evals=evals))
    monkeypatch.setattr(lmai_ultimate, "run_lumo_ultimate",
                        functools.partial(lmai_ultimate.run_lumo_ultimate, max_evals=evals))
    # Review 3 (cờ bật): một chuỗi mỗi job, cũng dừng theo số lượt.
    monkeypatch.setattr(lmai_sa, "run_review3_chain", functools.partial(lmai_sa.run_review3_chain, max_evals=evals))
    monkeypatch.setattr(lmai_ultimate, "run_review3_chain",
                        functools.partial(lmai_ultimate.run_review3_chain, max_evals=evals))


def set_case_flags(monkeypatch, case, review3: bool = False):
    from app.config.settings import settings

    _, _, _, flags, lmai = case
    monkeypatch.setattr(settings, "PACKING_REVIEW3", review3)
    monkeypatch.setattr(settings, "PHYSICS_RULES_V2", False)
    monkeypatch.setattr(settings, "PLAN_SCORE_J", False)
    monkeypatch.setattr(settings, "OPTIMIZATION_LMAI_BUILDER_ENABLED", lmai)
    monkeypatch.setattr(settings, "OPTIMIZATION_PARALLEL_WORKERS", 0)
    for k, v in flags.items():
        monkeypatch.setattr(settings, k, v)


def run(case):
    from app.service.optimize.optimization_client import OptimizationClient

    _, seed, kw, _, _ = case
    return OptimizationClient(engine_url="").solve_candidates(bai(seed, **kw))


def main(path: str) -> None:
    import pytest

    out = {}
    with pytest.MonkeyPatch.context() as mp:
        patch_search(mp)
        for case in CASES:
            with pytest.MonkeyPatch.context() as mc:
                set_case_flags(mc, case)
                out[case[0]] = dump(run(case))
                print(case[0], len(out[case[0]]["candidates"]), file=sys.stderr)
    with open(path, "w", encoding="utf-8") as fh:
        json.dump(out, fh, ensure_ascii=False, indent=1, sort_keys=True)


if __name__ == "__main__":
    main(sys.argv[1])
