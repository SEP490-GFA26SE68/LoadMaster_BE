# Chép từ LoadMaster_AI/lmai/r3_restraint.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Cảnh báo kiện dễ đổ / dễ trượt khi xe phanh và vào cua (luật chốt 22/12/2026) — chỉ cảnh báo, không chặn phương án.

Gia tốc theo EN 12195-1: 0,8 g về phía trước khi phanh, 0,5 g sang hai bên khi vào cua. Một kiện
- **trượt** khi gia tốc (tính theo g) lớn hơn hệ số ma sát;
- **đổ** khi gia tốc lớn hơn cạnh đáy theo hướng đó / chiều cao (trọng tâm coi như ở giữa kiện);
trừ khi đúng phía đó có vách thùng, vật cản hoặc kiện kề bên chắn, khe hở không quá `MAX_GAP_CM`. Vật chắn thấp hơn trọng
tâm của kiện chỉ giữ cho khỏi trượt. Không xét dây chằng và không xét kiện chắn có tự đứng vững hay không: kiện đầu hàng
bị hở đã có cảnh báo của chính nó.

Nguồn: European Best Practices Guidelines on Cargo Securing for Road Transport, 2014 — gia tốc trang 18–19, khe hở 15 cm,
hệ số ma sát phụ lục 3 trang 88 (trích EN 12195-1:2010 phụ lục B: gỗ bào / màng co trên ván ép 0,3); bản 2006 của EC trang
107: thùng carton trên carton 0,35. Dùng **một hệ số giả định 0,3** cho mọi kiện; mọi giá trị dưới 0,5 cho cùng kết quả."""
from __future__ import annotations

from typing import Any, Dict, List, Sequence, Tuple

import numpy as np

BRAKING_G = 0.8
CORNERING_G = 0.5
FRICTION = 0.3
MAX_GAP_CM = 15.0
TOL = 1e-6

BRAKING, CORNERING = "BRAKING", "CORNERING"


def assumptions() -> Dict[str, Any]:
    """Các số đã dùng, đi kèm kết quả để màn hình ghi rõ hệ số ma sát là giả định."""
    return {"braking_g": BRAKING_G, "cornering_g": CORNERING_G, "friction": FRICTION, "max_gap_cm": MAX_GAP_CM,
            "friction_assumed": True}


def _held(lo: np.ndarray, hi: np.ndarray, solids_lo: np.ndarray, solids_hi: np.ndarray, axis: int, forward: bool,
          wall_gap: np.ndarray) -> Tuple[np.ndarray, np.ndarray]:
    """(giữ khỏi trượt, giữ khỏi đổ) của từng kiện về một phía của `axis` (forward: phía toạ độ tăng)."""
    gap = solids_lo[None, :, axis] - hi[:, None, axis] if forward else lo[:, None, axis] - solids_hi[None, :, axis]
    near = (gap >= -0.5) & (gap <= MAX_GAP_CM + TOL)
    for other in range(3):
        if other != axis:
            near &= np.minimum(hi[:, None, other], solids_hi[None, :, other]) \
                - np.maximum(lo[:, None, other], solids_lo[None, :, other]) > TOL
    wall = wall_gap <= MAX_GAP_CM + TOL
    middle = (lo[:, 2] + hi[:, 2]) / 2
    high = near & (solids_hi[None, :, 2] >= middle[:, None] - TOL)
    return wall | near.any(axis=1), wall | high.any(axis=1)


def loose_when(vehicle, boxes: Sequence) -> List[Tuple[List[str], List[str]]]:
    """Mỗi kiện của `boxes` (có x, y, z, l, w, h): (các tình huống dễ đổ, các tình huống dễ trượt)."""
    if not boxes:
        return []
    lo = np.array([(b.x, b.y, b.z) for b in boxes], dtype=float)
    size = np.array([(b.l, b.w, b.h) for b in boxes], dtype=float)
    hi = lo + size
    solids = [(o.x, o.y, o.z, o.l, o.w, o.h) for o in (vehicle.obstacles or [])]
    extra = np.array(solids, dtype=float).reshape(-1, 6)
    solids_lo = np.vstack([lo, extra[:, :3]])
    solids_hi = np.vstack([hi, extra[:, :3] + extra[:, 3:]])
    # x = 0 là vách trước: phanh dồn hàng về phía đó; vào cua dồn sang trái hoặc phải
    slide_x, tip_x = _held(lo, hi, solids_lo, solids_hi, 0, False, lo[:, 0])
    slide_l, tip_l = _held(lo, hi, solids_lo, solids_hi, 1, False, lo[:, 1])
    slide_r, tip_r = _held(lo, hi, solids_lo, solids_hi, 1, True, float(vehicle.inner_w) - hi[:, 1])
    cases = ((BRAKING, BRAKING_G, size[:, 0] / size[:, 2], slide_x, tip_x),
             (CORNERING, CORNERING_G, size[:, 1] / size[:, 2], slide_l & slide_r, tip_l & tip_r))
    out: List[Tuple[List[str], List[str]]] = []
    for i in range(len(boxes)):
        tips = [name for name, g, ratio, _, held in cases if g > ratio[i] + TOL and not held[i]]
        slides = [name for name, g, _, held, _ in cases if g > FRICTION and not held[i]]
        out.append((tips, slides))
    return out
