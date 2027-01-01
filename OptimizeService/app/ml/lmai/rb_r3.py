# Chép từ LoadMaster_AI/lmai/rb_r3.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Bộ bài Review 3 (giai đoạn 0.4 của `E:\\SEP490\\KE-HOACH-CODE-LAI-REVIEW3.md`).

    from lmai import rb_r3
    for b in rb_r3.problems("rb-r3-dev"):          # Bai(seed, o, nhan, problem)
        ...
    rb_r3.problems("rb-r3-dev", o=[5, 6], limit=3)  # lọc ô, tối đa 3 bài mỗi ô

Các bộ:

- `rb-r3-dev`  — chỉnh thuật toán. 144 ô × 10 bài = 1.440 bài.
- `rb-r3-test` — bộ kiểm cuối, 144 ô × 20 bài = 2.880 bài. **Chỉ chạy một lần ở giai đoạn 7.** Dải seed đăng ký ở
  `seed_guard` (train từ chối); `problems("rb-r3-test")` từ chối nếu không truyền `kiem_cuoi=True` (hoặc biến môi trường
  `LMAI_R3_KIEM_CUOI=1`).
- `rb-r3-test-2` — bộ kiểm cuối thứ hai, cùng cách sinh; đã chạy một lần ngày 22–23/12/2026.
- `rb-r3-big`  — đo thời gian: 10 bài 200 kiện + 10 bài 500 kiện, 3 điểm giao, độ đầy 50 %.
- `rb-r3-test-3` — bộ kiểm cuối của lõi xếp mới (nâng cấp 24/12/2026, `E:\\SEP490\\KE-HOACH-NANG-CAP-XEP-DAY.md` mục 2.4):
  cùng 144 ô và cách sinh, 20 bài mỗi ô. Chỉ chạy một lần.
- Hai bộ phụ của phép đo đó, khoá như bộ kiểm cuối (chỉnh tham số thì dùng `rb-r3-dev`), không dùng cho kết luận bật cờ:
  - `rb-r3-cat-kin` — bài CHẮC CHẮN có cách xếp đủ mọi kiện (`cut_case`: cắt khối lọt khung cửa thành kiện): 30 / 55 kiện ×
    độ đầy 70 / 75 / 80 / 85 %, 3 điểm giao, 20 bài mỗi ô = 160 bài. Ô o = i_n × 4 + i_day (0 … 7).
  - `rb-r3-nhieu-kien` — 120–160 kiện: độ đầy 50 / 60 / 70 / 80 % × kích thước `vua` / `moi_kien`, khối lượng `chenh`, 3
    điểm giao, 10 bài mỗi ô = 80 bài. Ô o = i_day × 2 + i_kt (0 … 7).

Ô (dev / test) = độ đầy thể tích 30/40/50/60/70/80 % × đa dạng kích thước 4 mức × đa dạng khối lượng 2 mức × số điểm giao
1/3/5; 40–70 kiện một bài. Chỉ số ô o = ((i_day × 4 + i_kt) × 2 + i_kl) × 3 + i_dg (0 … 143).
Seed = gốc của bộ + 100 × o + thứ tự bài trong ô (dev 0–9, test 0–19): (bộ, ô, thứ tự) → seed, tái lập được. Mã băm nội dung
của ba bộ thêm 24/12/2026 ở `SET_SHA256` (`digest`): bài sinh ra khác (đổi mã sinh, đổi numpy) thì mã băm lệch.

Dải seed (chưa dùng ở đâu — đã dò `lmai/`, `scripts/`, `configs/`, `PROGRESS.md` ngày 16/12/2026; PPO lấy seed môi trường
= seed × 1.000.003 + i × 10.000.000, các lần train dùng seed 1 và 3 nên dải 9.xxx.xxx chỉ bị chạm khi một môi trường đi
quá 6 triệu bài):

| Bộ | Dải seed |
|---|---|
| rb-r3-dev | [9.100.000; 9.114.310) — ô o dùng 9.100.000 + 100 o + (0…9) |
| rb-r3-test | [9.200.000; 9.214.320) — ô o dùng 9.200.000 + 100 o + (0…19). Đã chạy 17–18/12/2026, không chạy lại |
| rb-r3-test-2 | [9.400.000; 9.414.320) — bộ kiểm cuối mới sau các quyết định 22/12/2026, cùng cách sinh |
| rb-r3-big | [9.300.000; 9.300.020) |
| rb-r3-test-3 | [9.500.000; 9.514.320) — chưa bộ giải nào chạy trên đó |
| rb-r3-cat-kin | [9.600.000; 9.600.720) — ô o dùng 9.600.000 + 100 o + (0…19) |
| rb-r3-nhieu-kien | [9.700.000; 9.700.710) — ô o dùng 9.700.000 + 100 o + (0…9) |

Ba dải thêm ngày 24/12/2026 đã dò trong mã, dữ liệu và kết quả cũ (120.635 file): không hạt giống nào nằm trong đó.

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

Bộ cắt kín (`cut_case`, chuyển từ `NGHIEN-CUU-DO-DAY/cut.py`): cùng ba xe trên; khác bản nghiên cứu ở ba chỗ, có chủ ý — bài có
ĐÚNG số kiện của ô (bản cũ lệch vài kiện), thứ tự và mã kiện được xáo, kích thước khai theo một hướng xoay ngẫu nhiên được phép
(để thứ tự hay kích thước khai không lộ cách xếp gốc).
"""
from __future__ import annotations

import hashlib
import json
import math
import os
import random
from dataclasses import asdict, dataclass, replace
from typing import Dict, Iterable, Iterator, List, Optional, Sequence, Tuple

from .generator import GenConfig, generate, seed_vehicle
from .problem import ROTATIONS, Package, Placement, Problem, Stop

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
    "rb-r3-test-3": {"seed": 9_500_000, "per_cell": 20},
    "rb-r3-cat-kin": {"seed": 9_600_000, "per_cell": 20, "cells": 8},
    "rb-r3-nhieu-kien": {"seed": 9_700_000, "per_cell": 10, "cells": 8},
}
USED_TESTS = ("rb-r3-test", "rb-r3-test-2")    # đã chạy (17–18/12 và 22–23/12/2026): không chạy lại
SIDE_TESTS = ("rb-r3-cat-kin", "rb-r3-nhieu-kien")   # bộ phụ của phép đo cuối lõi mới
FINAL_TEST = "rb-r3-test-3"                    # bộ kiểm cuối đang dùng
FINAL_TESTS = USED_TESTS + (FINAL_TEST,) + SIDE_TESTS   # mỗi bộ chỉ chạy một lần
# mã băm nội dung (`digest`) lúc sinh lần đầu, 24/12/2026; script đo so lại trước khi chạy
SET_SHA256: Dict[str, str] = {
    "rb-r3-test-3": "ef79391a42325a3031e2ecff3c157f71a80456dbdef21ec7c0e3cfd141bdcf65",
    "rb-r3-cat-kin": "bad4e94af2ff9e64ab92db6b11913fd54a7f557c2107afa18510e78249e9d3b8",
    "rb-r3-nhieu-kien": "b64fee4719f1efaeab7be59f2b24c1ba7116153a99634fe8fc224a9bd2d35707",
}
FINAL_TEST_ENV = "LMAI_R3_KIEM_CUOI"
BIG_SIZES = (200,) * 10 + (500,) * 10
CUT_N = (30, 55)                               # rb-r3-cat-kin
CUT_FILLS = (0.70, 0.75, 0.80, 0.85)
MANY_N = (120, 160)                            # rb-r3-nhieu-kien
MANY_FILLS = (0.50, 0.60, 0.70, 0.80)
MANY_SIZES = ("vua", "moi_kien")
SIDE_STOPS = 3                                 # số điểm giao của hai bộ phụ

_SIZE_KW = {
    "it_ma": dict(skus_per_stop=(1, 4)),
    "vua": dict(skus_per_stop=(5, 10)),
    "moi_kien": dict(skus_per_stop=(10 ** 6, 10 ** 6), p_round5=0.0),
    "moi_kien_chenh": dict(skus_per_stop=(10 ** 6, 10 ** 6), p_round5=0.0, size_spread=0.6, aspect_spread=0.45),
}
_WEIGHT_KW = {"deu": dict(density_spread=0.05), "chenh": dict(density_spread=1.0)}


def n_cells(name: str) -> int:
    """Số ô của bộ (0 với rb-r3-big, bộ không chia ô)."""
    s = SETS[name]
    return 0 if "n" in s else int(s.get("cells", N_CELLS))


def seed_range(name: str) -> range:
    s = SETS[name]
    if "n" in s:
        return range(s["seed"], s["seed"] + s["n"])
    return range(s["seed"], s["seed"] + CELL_STRIDE * (n_cells(name) - 1) + s["per_cell"])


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


def many_config(day: float, kich_thuoc: str) -> GenConfig:
    """Cấu hình bộ sinh của rb-r3-nhieu-kien: như một ô của lưới 144, chỉ khác số kiện."""
    return replace(base_config(), n_packages=MANY_N, n_stops=(SIDE_STOPS, SIDE_STOPS), fill=(day, day),
                   weight_frac=_weight_frac(day), **_SIZE_KW[kich_thuoc], **_WEIGHT_KW["chenh"])


def label(name: str, o: int) -> dict:
    """Nhãn ô `o` của bộ `name`. `bao_dam`: mọi bài của ô chắc chắn có cách xếp đủ kiện."""
    if name not in SIDE_TESTS:
        return cell_label(o)
    if not 0 <= o < n_cells(name):
        raise ValueError(f"{name}: ô {o} ngoài 0…{n_cells(name) - 1}")
    if name == "rb-r3-cat-kin":
        i_n, i_day = divmod(o, len(CUT_FILLS))
        return {"o": o, "day": CUT_FILLS[i_day], "kich_thuoc": "cat_kin", "khoi_luong": "cat_kin", "diem_giao": SIDE_STOPS,
                "n_nham": CUT_N[i_n], "bao_dam": True}
    i_day, i_kt = divmod(o, len(MANY_SIZES))
    return {"o": o, "day": MANY_FILLS[i_day], "kich_thuoc": MANY_SIZES[i_kt], "khoi_luong": "chenh",
            "diem_giao": SIDE_STOPS}


# --- bài chắc chắn có lời giải: cắt một khối dỡ được thành kiện -----------------------------------------------------------

def _overlap(b, q) -> int:
    """Diện tích chung trên mặt sàn của hai khối (x, y, z, dài, rộng, cao)."""
    a = min(b[0] + b[3], q[0] + q[3]) - max(b[0], q[0])
    c = min(b[1] + b[4], q[1] + q[4]) - max(b[1], q[1])
    return a * c if a > 0 and c > 0 else 0


def _cut_blocks(rnd: random.Random, v, n: int, day: float) -> Optional[list]:
    """Cắt khối vừa khung cửa thành ~n khối nguyên cm, rồi bỏ bớt khối không bị đè tới khi tổng thể tích ≈ `day` thùng."""
    size = (int(v.inner_l), int(v.door_w), int(min(v.door_h, v.inner_h)))
    m = int(n * 0.985 * size[0] * size[1] * size[2] / v.volume / day) + 1
    blocks = [(0, 0, 0) + size]
    for _ in range(5000):
        if len(blocks) >= m:
            break
        blocks.sort(key=lambda b: -b[3] * b[4] * b[5] * rnd.uniform(0.5, 1))
        b = blocks.pop(0)
        ax = max(range(3), key=lambda i: b[3 + i] * rnd.uniform(0.6, 1) * (b[3 + i] >= 40))
        c = int(b[3 + ax] * rnd.uniform(0.35, 0.65))
        if min(c, b[3 + ax] - c) < 15:
            blocks.append(b)
            continue
        lo, hi = list(b), list(b)
        lo[3 + ax] = c
        hi[ax] += c
        hi[3 + ax] -= c
        blocks += [tuple(lo), tuple(hi)]
    else:
        return None
    vol = sum(b[3] * b[4] * b[5] for b in blocks)
    while vol > (day + 0.004) * v.volume:
        top = [b for b in blocks if vol - b[3] * b[4] * b[5] >= (day - 0.01) * v.volume
               and not any(q[2] == b[2] + b[5] and _overlap(b, q) for q in blocks)]
        if not top:
            break
        b = rnd.choice(top)
        blocks.remove(b)
        vol -= b[3] * b[4] * b[5]
    return blocks


def cut_case(seed: int, n: int, day: float, stops: int = SIDE_STOPS, max_attempts: int = 400
             ) -> Tuple[Problem, List[Placement], int]:
    """(bài đúng `n` kiện, cách xếp gốc đủ kiện, số lần thử). Tất định theo tham số. Chỉ trả bài mà cách xếp gốc qua đủ
    luật cứng Review 3 của `validate` (tại chỗ, dỡ được, `final_checks`)."""
    from . import validate
    v = seed_vehicle(VEHICLES[seed % len(VEHICLES)])
    for attempt in range(1, max_attempts + 1):
        rnd = random.Random(f"{seed}/{attempt}")
        blocks = _cut_blocks(rnd, v, n, day)
        if blocks is None or len(blocks) != n:
            continue
        got = _cut_problem(rnd, v, blocks, day, stops, int(seed), validate)
        if got is not None:
            return got[0], got[1], attempt
    raise RuntimeError(f"cut_case({seed}, {n}, {day}): {max_attempts} lần thử không ra bài có lời giải")


def _cut_problem(rnd: random.Random, v, blocks: list, day: float, stops: int, seed: int, validate):
    n = len(blocks)
    vol = [b[3] * b[4] * b[5] for b in blocks]
    density = rnd.uniform(0.8, 1.1) * day * v.max_payload_kg * 0.85 / sum(vol)
    kg = [max(1.0, x * density * math.exp(rnd.gauss(0, 0.5))) for x in vol]
    scale = min(1.0, 0.95 * v.max_payload_kg / sum(kg))
    kg = [max(0.1, math.floor(x * scale * 100) / 100) for x in kg]
    load = [0.0] * n                                  # tải mỗi khối nhận trong cách xếp gốc
    for i in sorted(range(n), key=lambda i: -blocks[i][2]):
        under = [(j, _overlap(blocks[i], q)) for j, q in enumerate(blocks) if q[2] + q[5] == blocks[i][2]]
        area = sum(a for _, a in under)
        for j, a in under:
            if a:
                load[j] += (kg[i] + load[i]) * a / area
    ids = list(range(n))
    rnd.shuffle(ids)
    packages: List[Optional[Package]] = [None] * n
    placed = []
    for i, b in enumerate(blocks):
        packed = [float(x) for x in b[3:]]
        rots = [0, 1] if rnd.random() < 0.5 else [0, 1, 2, 3, 4, 5]
        rot = rnd.choice(rots)
        size = [0.0] * 3                              # kích thước khai: xoay theo `rot` thì ra đúng khối đã cắt
        for axis, source in enumerate(ROTATIONS[rot]):
            size[source] = packed[axis]
        limit = math.ceil(max(load[i] * 1.05, kg[i] * rnd.uniform(3, 10)) * 100) / 100
        pid = f"P{ids[i] + 1:03d}"
        packages[ids[i]] = Package(pid, *size, kg[i], 1, rots, limit)
        placed.append(Placement(pid, float(b[0]), b[1] + v.door_y_min, float(b[2]), *packed, rot, 1, None))
    placed.sort(key=lambda q: (q.z, q.x, q.y))
    p = Problem(v, packages, [Stop(str(s + 1), s + 1) for s in range(stops)], seed=seed, physics_v2=True, review3=True)
    order: List[int] = []                             # trình tự dỡ được của cách xếp gốc → chia đều cho các điểm giao
    if validate.placement_violations(p, placed) or validate.unload_check(p, placed, order=order):
        return None
    by_id = {q.id: q for q in packages}
    for r, i in enumerate(order):
        by_id[placed[i].package_id].stop_index = 1 + min(stops - 1, r * stops // n)
    if (validate.placement_violations(p, placed) or validate.unload_check(p, placed)
            or not validate.final_checks(p, placed).valid):
        return None
    return p, placed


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
    if not 0 <= int(o) < n_cells(name):
        raise ValueError(f"{name}: ô {o} ngoài 0…{n_cells(name) - 1}")
    return s["seed"] + CELL_STRIDE * int(o) + k


def _guard(name: str, kiem_cuoi: bool) -> None:
    if name not in SETS:
        raise ValueError(f"bộ bài lạ {name!r} — có: {', '.join(SETS)}")
    if name in FINAL_TESTS and not (kiem_cuoi or os.environ.get(FINAL_TEST_ENV) == "1"):
        raise PermissionError(f"{name} là bộ kiểm cuối, chỉ chạy một lần — truyền kiem_cuoi=True "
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
        nhan = label(name, int(o))
        if name == "rb-r3-cat-kin":
            p = cut_case(seed, nhan["n_nham"], nhan["day"])[0]
        elif name == "rb-r3-nhieu-kien":
            p = generate(seed, many_config(nhan["day"], nhan["kich_thuoc"]))
        else:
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
    cells = range(n_cells(name)) if o is None else [int(x) for x in o]
    per = min(s["per_cell"], limit) if limit else s["per_cell"]
    for c in cells:
        for k in range(per):
            yield one(name, c, k, kiem_cuoi)


def problems(name: str, o: Optional[Sequence[int]] = None, limit: int = 0, kiem_cuoi: bool = False) -> List[Bai]:
    return list(iter_problems(name, o, limit, kiem_cuoi))


def digest(bais: Iterable[Bai]) -> str:
    """SHA-256 nội dung các bài theo đúng thứ tự (JSON của `Problem`, khoá xếp theo tên) — so với `SET_SHA256`."""
    h = hashlib.sha256()
    for b in bais:
        h.update(json.dumps(asdict(b.problem), sort_keys=True, ensure_ascii=False).encode("utf-8") + b"\n")
    return h.hexdigest()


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
