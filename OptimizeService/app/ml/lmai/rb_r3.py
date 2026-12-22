# Chép từ LoadMaster_AI/lmai/rb_r3.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Bộ bài Review 3 (giai đoạn 0.4 của `E:\\SEP490\\KE-HOACH-CODE-LAI-REVIEW3.md`).

    from lmai import rb_r3
    for b in rb_r3.problems("rb-r3-dev"):          # Bai(seed, o, nhan, problem)
        ...
    rb_r3.problems("rb-r3-dev", o=[5, 6], limit=3)  # lọc ô, tối đa 3 bài mỗi ô

Ba bộ:

- `rb-r3-dev`  — chỉnh thuật toán. 144 ô × 10 bài = 1.440 bài.
- `rb-r3-test` — bộ kiểm cuối, 144 ô × 20 bài = 2.880 bài. **Chỉ chạy một lần ở giai đoạn 7.** Dải seed đăng ký ở
  `seed_guard` (train từ chối); `problems("rb-r3-test")` từ chối nếu không truyền `kiem_cuoi=True` (hoặc biến môi trường
  `LMAI_R3_KIEM_CUOI=1`).
- `rb-r3-big`  — đo thời gian: 10 bài 200 kiện + 10 bài 500 kiện, 3 điểm giao, độ đầy 50 %.

Ô (dev / test) = độ đầy thể tích 30/40/50/60/70/80 % × đa dạng kích thước 4 mức × đa dạng khối lượng 2 mức × số điểm giao
1/3/5; 40–70 kiện một bài. Chỉ số ô o = ((i_day × 4 + i_kt) × 2 + i_kl) × 3 + i_dg (0 … 143).
Seed = gốc của bộ + 100 × o + thứ tự bài trong ô (dev 0–9, test 0–19): (bộ, ô, thứ tự) → seed, tái lập được.

Dải seed (chưa dùng ở đâu — đã dò `lmai/`, `scripts/`, `configs/`, `PROGRESS.md` ngày 16/12/2026; PPO lấy seed môi trường
= seed × 1.000.003 + i × 10.000.000, các lần train dùng seed 1 và 3 nên dải 9.xxx.xxx chỉ bị chạm khi một môi trường đi
quá 6 triệu bài):

| Bộ | Dải seed |
|---|---|
| rb-r3-dev | [9.100.000; 9.114.310) — ô o dùng 9.100.000 + 100 o + (0…9) |
| rb-r3-test | [9.200.000; 9.214.320) — ô o dùng 9.200.000 + 100 o + (0…19). Đã chạy 17–18/12/2026, không chạy lại |
| rb-r3-test-2 | [9.400.000; 9.414.320) — bộ kiểm cuối mới sau các quyết định 22/12/2026, cùng cách sinh |
| rb-r3-big | [9.300.000; 9.300.020) |

Cách sinh (`lmai.generator`, cấu hình `cell_config`) — GIẢ ĐỊNH để đo, không phải số hàng thật:

- Luật mới (`v3`, `Problem.physics_v2`) như bản chạy thật (backend chạy `PHYSICS_RULES_V2=true`); không kiện bắt buộc, không
  ưu tiên, không tải trọng sàn, không vật cản (các luật này bỏ ở Review 3).
- Xe: 3 xe tải mẫu khai đủ cửa + 6 thông số trục, ba cỡ — Hino XZU720 (3,5 t, 520 × 200 × 200), Isuzu NQR 550 (5,5 t,
  570 × 210 × 215), Hyundai HD210 (9,5 t, 720 × 235 × 240); bộ sinh rút một xe theo seed.
- Mọi kiện có loại kiện (được xoay: 50 % chỉ xoay đứng, 50 % đủ 6 hướng) và tải chồng (σ khai); 10 % mã hàng không chịu
  tải (σ = 0); không hàng dễ vỡ. Mọi kiện lọt thùng + cửa ở ít nhất một hướng được phép (`GenConfig.fit_allowed`).
- Đa dạng kích thước: `it_ma` 1–4 mã mỗi điểm giao; `vua` 5–10 mã; `moi_kien` mỗi kiện một mã; `moi_kien_chenh` mỗi
  kiện một mã, độ lệch log-cỡ 0,6 (thường 0,25) và log-tỉ lệ cạnh 0,45 (thường 0,3). Hai mức "mỗi kiện" làm tròn cạnh
  tới 1 cm (thường 60 % mã hàng làm tròn 5 cm) để hai mã ít khi trùng cỡ; trùng vẫn có thể (đếm ở `nhan["so_co"]`).
- Đa dạng khối lượng: `deu` độ lệch log-mật độ 0,05 (gần đều); `chenh` 1,0 (mật độ chênh hàng chục lần).
- Tổng khối lượng = tải trọng × U(0,8 d; 1,1 d) với d = độ đầy nhắm, chặn trên 0,9 tải trọng → không bài nào vượt tải
  (kiểm lại trên bài đã sinh: `Bai.nhan["kl_tai"] ≤ 1`).
- Độ đầy nhắm là `fill` của bộ sinh; độ đầy thật = tổng thể tích kiện / thể tích thùng, đo trên bài đã sinh (`nhan["day_that"]`).
"""
from __future__ import annotations

import os
from dataclasses import dataclass, replace
from typing import Dict, Iterator, List, Optional, Sequence

from .generator import GenConfig, generate
from .problem import Problem

FILLS = (0.30, 0.40, 0.50, 0.60, 0.70, 0.80)
SIZES = ("it_ma", "vua", "moi_kien", "moi_kien_chenh")
WEIGHTS = ("deu", "chenh")
STOPS = (1, 3, 5)
N_CELLS = len(FILLS) * len(SIZES) * len(WEIGHTS) * len(STOPS)   # 144
N_PACKAGES = (40, 70)
VEHICLES = (3, 1, 0)        # chỉ số SEED_VEHICLES: Hino XZU720, Isuzu NQR 550, Hyundai HD210
CELL_STRIDE = 100

SETS: Dict[str, dict] = {
    "rb-r3-dev": {"seed": 9_100_000, "per_cell": 10},
    "rb-r3-test": {"seed": 9_200_000, "per_cell": 20},
    "rb-r3-big": {"seed": 9_300_000, "n": 20},
    "rb-r3-test-2": {"seed": 9_400_000, "per_cell": 20},
}
FINAL_TESTS = ("rb-r3-test", "rb-r3-test-2")   # mỗi bộ chỉ chạy một lần
FINAL_TEST = "rb-r3-test-2"                    # bộ kiểm cuối đang dùng; rb-r3-test đã chạy 17–18/12/2026
FINAL_TEST_ENV = "LMAI_R3_KIEM_CUOI"
BIG_SIZES = (200,) * 10 + (500,) * 10

_SIZE_KW = {
    "it_ma": dict(skus_per_stop=(1, 4)),
    "vua": dict(skus_per_stop=(5, 10)),
    "moi_kien": dict(skus_per_stop=(10 ** 6, 10 ** 6), p_round5=0.0),
    "moi_kien_chenh": dict(skus_per_stop=(10 ** 6, 10 ** 6), p_round5=0.0, size_spread=0.6, aspect_spread=0.45),
}
_WEIGHT_KW = {"deu": dict(density_spread=0.05), "chenh": dict(density_spread=1.0)}


def seed_range(name: str) -> range:
    s = SETS[name]
    if "n" in s:
        return range(s["seed"], s["seed"] + s["n"])
    return range(s["seed"], s["seed"] + CELL_STRIDE * (N_CELLS - 1) + s["per_cell"])


def cell_label(o: int) -> dict:
    if not 0 <= o < N_CELLS:
        raise ValueError(f"ô {o} ngoài 0…{N_CELLS - 1}")
    i_dg = o % len(STOPS)
    i_kl = (o // len(STOPS)) % len(WEIGHTS)
    i_kt = (o // (len(STOPS) * len(WEIGHTS))) % len(SIZES)
    i_day = o // (len(STOPS) * len(WEIGHTS) * len(SIZES))
    return {"o": o, "day": FILLS[i_day], "kich_thuoc": SIZES[i_kt], "khoi_luong": WEIGHTS[i_kl], "diem_giao": STOPS[i_dg]}


def cell_index(day: float, kich_thuoc: str, khoi_luong: str, diem_giao: int) -> int:
    i_day = min(range(len(FILLS)), key=lambda i: abs(FILLS[i] - day))
    return ((i_day * len(SIZES) + SIZES.index(kich_thuoc)) * len(WEIGHTS) + WEIGHTS.index(khoi_luong)) * len(STOPS) \
        + STOPS.index(diem_giao)


def base_config() -> GenConfig:
    return GenConfig(v3=True, vehicles=list(VEHICLES), p_fragile=0.0, p_nonstack=0.10, p_norot=0.0, p_upright=0.5,
                     p_sigma_missing=0.0, p_must_load=0.0, must_load_max_fill=-1.0, p_priority=0.0, p_floor=0.0,
                     p_dense_sku=0.0, fit_allowed=True)


def _weight_frac(day: float):
    return (0.8 * day, min(0.9, 1.1 * day))


def cell_config(o: int) -> GenConfig:
    c = cell_label(o)
    return replace(base_config(), n_packages=N_PACKAGES, n_stops=(c["diem_giao"], c["diem_giao"]),
                   fill=(c["day"], c["day"]), weight_frac=_weight_frac(c["day"]), **_SIZE_KW[c["kich_thuoc"]],
                   **_WEIGHT_KW[c["khoi_luong"]])


def big_config(k: int) -> GenConfig:
    n = BIG_SIZES[k]
    return replace(base_config(), n_packages=(n, n), n_stops=(3, 3), fill=(0.5, 0.5), weight_frac=_weight_frac(0.5),
                   **_SIZE_KW["vua"], **_WEIGHT_KW["chenh"])


@dataclass
class Bai:
    bo: str
    seed: int
    o: Optional[int]          # chỉ số ô (None ở rb-r3-big)
    k: int                    # thứ tự bài trong ô (rb-r3-big: thứ tự trong bộ)
    nhan: dict                # nhãn ô + số đo trên bài đã sinh
    problem: Problem

    @property
    def key(self) -> str:
        return f"{self.bo}/{self.seed}"


def measure(p: Problem) -> dict:
    v = p.vehicle
    vol = sum(k.volume for k in p.packages)
    kg = sum(k.weight for k in p.packages)
    return {"xe": v.name, "so_kien": len(p.packages), "so_co": len({tuple(sorted((k.l, k.w, k.h))) for k in p.packages}),
            "day_that": vol / v.volume, "kl_tai": kg / v.max_payload_kg}


def seed_of(name: str, o: Optional[int], k: int) -> int:
    s = SETS[name]
    if "n" in s:
        if not 0 <= k < s["n"]:
            raise ValueError(f"{name}: bài {k} ngoài 0…{s['n'] - 1}")
        return s["seed"] + k
    if not 0 <= k < s["per_cell"]:
        raise ValueError(f"{name}: bài {k} ngoài 0…{s['per_cell'] - 1}")
    return s["seed"] + CELL_STRIDE * int(o) + k


def _guard(name: str, kiem_cuoi: bool) -> None:
    if name not in SETS:
        raise ValueError(f"bộ bài lạ {name!r} — có: {', '.join(SETS)}")
    if name in FINAL_TESTS and not (kiem_cuoi or os.environ.get(FINAL_TEST_ENV) == "1"):
        raise PermissionError(f"{name} là bộ kiểm cuối, chỉ chạy một lần ở giai đoạn 7 — truyền kiem_cuoi=True "
                              f"(hoặc {FINAL_TEST_ENV}=1) khi đúng là lần chạy đó")


def one(name: str, o: Optional[int], k: int, kiem_cuoi: bool = False, review3: bool = False) -> Bai:
    """review3: bật luật cứng Review 3 trên bài (`Problem.review3`); bài sinh ra không đổi."""
    _guard(name, kiem_cuoi)
    seed = seed_of(name, o, k)
    if "n" in SETS[name]:
        n = BIG_SIZES[k]
        nhan = {"o": None, "day": 0.5, "kich_thuoc": "vua", "khoi_luong": "chenh", "diem_giao": 3, "n_nham": n}
        p = generate(seed, big_config(k))
        o = None
    else:
        nhan = cell_label(int(o))
        p = generate(seed, cell_config(int(o)))
    nhan = dict(nhan, **measure(p))
    p.review3 = bool(review3)
    return Bai(name, seed, o, k, nhan, p)


def iter_problems(name: str, o: Optional[Sequence[int]] = None, limit: int = 0, kiem_cuoi: bool = False) -> Iterator[Bai]:
    """Các bài của bộ `name`, theo ô rồi theo thứ tự. `o`: chỉ các ô này; `limit`: tối đa bấy nhiêu bài mỗi ô (rb-r3-big:
    cả bộ)."""
    _guard(name, kiem_cuoi)
    s = SETS[name]
    if "n" in s:
        n = min(s["n"], limit) if limit else s["n"]
        for k in range(n):
            yield one(name, None, k, kiem_cuoi)
        return
    cells = range(N_CELLS) if o is None else [int(x) for x in o]
    per = min(s["per_cell"], limit) if limit else s["per_cell"]
    for c in cells:
        for k in range(per):
            yield one(name, c, k, kiem_cuoi)


def problems(name: str, o: Optional[Sequence[int]] = None, limit: int = 0, kiem_cuoi: bool = False) -> List[Bai]:
    return list(iter_problems(name, o, limit, kiem_cuoi))


def cells_where(day: Sequence[float] = FILLS, kich_thuoc: Sequence[str] = SIZES, khoi_luong: Sequence[str] = WEIGHTS,
                diem_giao: Sequence[int] = STOPS) -> List[int]:
    """Các ô thoả bộ lọc (dùng cho mẫu con)."""
    out = []
    for o in range(N_CELLS):
        c = cell_label(o)
        if (any(abs(c["day"] - d) < 1e-9 for d in day) and c["kich_thuoc"] in kich_thuoc
                and c["khoi_luong"] in khoi_luong and c["diem_giao"] in diem_giao):
            out.append(o)
    return out
