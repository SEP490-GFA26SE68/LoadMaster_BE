# Chép từ LoadMaster_AI/lmai/lumo_ultimate.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Lumo Ultimate (tên phát hành của Lumo-U, 03/12/2026) — điểm gọi duy nhất.

    from lmai.lumo_ultimate import LumoUltimate
    lu = LumoUltimate.load("models/Lumo-Ultimate.pt")        # nạp 1 lần
    plans = lu.solve(problem)                                  # {"A": PlanResult, "B": ..., "C": ...}

Một job = M9 (5 heuristic + DBLF, như bộ dựng `lmai` của backend) + mỗi hồ sơ một chuỗi tìm kiếm dựng lại phần đuôi
(`u_lns.anneal`) trong `seconds` giây. Điểm xuất phát: lời giải M9 tốt nhất của hồ sơ + `k` lời giải đầu của thứ tự tĩnh
trong file; `p_pool` phần lượt thử lấy lời giải từ kho. Chọn như sản phẩm: phương án hợp lệ, số kiện rồi J của hồ sơ.

Không phải mạng nơ-ron: file chỉ đóng góp kho 72 lời giải (`kho`) và thứ tự tĩnh (`meta["tinh"]`). Trọng số bộ chọn
(Ranker) có trong file nhưng không dùng (âm tính ở E3). Cấu hình và số đo: `models/Lumo-Ultimate.md`.
"""
from __future__ import annotations

import time
from typing import Dict, Optional, Sequence

from . import profiles as PF, sa, u_lns as L
from .packer import ORDERS
from .plan_score import score
from .problem import Problem
from .result import PlanResult

CODES = ("A", "B", "C")
CONFIG = {"k": 5, "p_pool": 0.3, "m9": True, "seconds": 10.0}   # = u_configs.U_FINAL + 10 s mỗi hồ sơ (cổng U8)


def _key(problem: Problem, r: Optional[PlanResult], prof):
    if r is None or not r.verdict.valid or not r.placements:
        return None
    return (len(r.placements), round(score(problem, r.placements, prof).j, 6))


class LumoUltimate:
    def __init__(self, kho: Sequence, tinh: Sequence[int], config: Optional[dict] = None, name: str = "Lumo Ultimate"):
        self.config = dict(CONFIG, **(config or {}))
        self.name = name
        self.kho = list(kho)
        tinh = list(tinh)
        self.order = [self.kho[i] for i in tinh + [i for i in range(len(self.kho)) if i not in set(tinh)]]

    @classmethod
    def load(cls, path: str, config: Optional[dict] = None) -> "LumoUltimate":
        """`.pt` (cần torch) hoặc `.kho.json` (chỉ kho + thứ tự tĩnh, không cần torch — bản dùng trong backend)."""
        if path.endswith(".json"):
            import json
            from .u_search import Sol2
            with open(path, encoding="utf-8") as fh:
                d = json.load(fh)
            return cls([Sol2.from_json(x) for x in d["kho"]], d["tinh"], config)
        from .u_model import UModel
        m = UModel.load(path)
        return cls(m.ranker.kho, m.meta["tinh"], config)

    def save_kho_json(self, path: str, tinh: Sequence[int], source: str = "") -> None:
        """Ghi kho + thứ tự tĩnh ra JSON (không torch). `tinh`: chỉ số thứ tự tĩnh như trong file .pt."""
        import json
        d = {"name": self.name, "source": source, "tinh": [int(i) for i in tinh], "kho": [s.to_json() for s in self.kho]}
        with open(path, "w", encoding="utf-8", newline="\n") as fh:
            json.dump(d, fh, ensure_ascii=False)
            fh.write("\n")

    def m9(self, problem: Problem):
        from .teacher import PRESETS
        env = sa.env_config()
        sols = [sa.Sol.of(w) for w in PRESETS] + [sa.Sol.of(sa.PRESET_DBLF, buf=1, rot=21)]
        return [(s, sa.decode(problem, s, None, env)) for s in sols]

    def search(self, problem: Problem, profile, deadline: float, m9_starts: Sequence = (), seed: int = 1,
               max_evals: Optional[int] = None):
        """Một chuỗi tìm kiếm cho một hồ sơ (mã hoặc PlanProfile). `m9_starts`: [(sa.Sol, PlanResult)] đã dựng — lấy
        cái tốt nhất theo hồ sơ làm điểm xuất phát đầu. Trả (PlanResult tốt nhất của chuỗi, LStats)."""
        c = self.config
        prof = PF.get(profile) if isinstance(profile, str) else profile
        first = [max(m9_starts, key=lambda x: sa.key_of(x[1], prof))[0]] if c["m9"] and m9_starts else []
        r, _, st = L.anneal(problem, prof, deadline, seed=seed, orders=tuple(ORDERS), pool=self.order,
                            p_pool=c["p_pool"], starts=first + self.order[: c["k"]], max_evals=max_evals)
        return r, st

    def solve(self, problem: Problem, profiles: Sequence[str] = CODES, seconds: Optional[float] = None,
              max_evals: Optional[int] = None, seed: int = 0) -> Dict[str, PlanResult]:
        """`max_evals` (thử nghiệm / test): dừng theo số lượt thay vì giờ → kết quả tất định."""
        c = self.config
        sec = c["seconds"] if seconds is None else seconds
        starts = self.m9(problem)
        out = {}
        for i, code in enumerate(profiles, 1):
            prof = PF.get(code)
            deadline = time.monotonic() + (1e9 if max_evals else sec)
            r, _ = self.search(problem, prof, deadline, starts, seed=seed + i, max_evals=max_evals)
            cands = [x for _, x in starts] + [r]
            best = max((x for x in cands if _key(problem, x, prof) is not None), key=lambda x: _key(problem, x, prof),
                       default=r)
            best.algorithm = self.name
            out[code] = best
        return out
