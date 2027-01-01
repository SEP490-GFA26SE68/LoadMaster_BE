"""
Review 3 giai đoạn 5 — gợi ý xe, lớp 2 (E:/SEP490/_fix/r3/gd5/thiet-ke.md G3–G5, mục 3.1). Không tạo job, không ghi
DB, không trừ credit.

Java đã lọc lớp 1 (kích thước, thể tích, khối lượng, xe rảnh ở kho) và gửi các xe còn lại. Ở đây mỗi LOẠI xe (xe cùng loại
cho cùng kết quả) được xếp thử một lần, theo thể tích lòng thùng tăng dần (G12), trong tổng ngân sách
`R3_SUGGEST_BUDGET_SEC`:

  - lượt 1, mọi loại: "Basic-1" = một lượt EP-DBLF của bộ dựng lmai + bước 4.4 (dồn nén, xếp nốt — `r3_plan.improve_result`);
    phương án đủ kiện qua lại luật của service (`evaluate_fixed_layout`) mới tính là xếp đủ;
  - lượt 2, các loại chưa đủ, nhỏ trước, khi còn ngân sách: M9 — đúng thứ gói Basic trả ra (`lmai_builder.build_layouts`:
    sáu lượt dựng, mỗi cách qua luật của service) + bước 4.4 (`review3_plans.improved_layouts`). Gói PRO / ULTIMATE
    (`algorithm_name`, cùng mã với job), cờ `PACKING_LOI_MOI` bật và lõi xếp mới dùng được thì lượt 2 là lõi mới (`_core_laps`):
    các loại nhỏ hơn xe nhỏ nhất đã đủ được tìm xoay vòng, mỗi vòng một lát giờ dài gấp đôi vòng trước, đi tiếp từ cách xếp
    tốt nhất đang có; loại nào đủ kiện thì dừng, giờ dồn cho loại nhỏ hơn. Lần chạy thật của BASIC không có lõi mới nên gợi ý
    cho BASIC (và khi vắng gói hoặc mã lạ) luôn là M9: không báo "xếp đủ" bằng thứ công ty đó không chạy được.

Kết quả mỗi loại: FULL (xếp đủ) · SHORT (thiếu kiện sau các lượt đã chạy) · NOT_TRIED (hết ngân sách, hoặc chưa xác nhận
được bằng luật của service) · CANNOT_FIT ("chắc chắn không vừa" theo `r3_plan.unfit_reasons`, như `review3_plans.unfit_of`).
"""
from __future__ import annotations

import logging
import time
from dataclasses import dataclass, field
from typing import Any, Optional, Sequence

from app.config.settings import settings
from app.constant.optimization.plan_algorithm import PlanAlgorithm
from app.dto.optimization.engine.problem_request import ProblemRequest, VehicleData
from app.exception.app_exception import AppException
from app.exception.error_code import ErrorCode
from app.ml.lmai import r3_plan
from app.service.optimize import review3_core, review3_plans
from app.service.optimize.algorithm_tier_service import AlgorithmTierService, SubscriptionTier

logger = logging.getLogger(__name__)

FULL = "FULL"
SHORT = "SHORT"
NOT_TRIED = "NOT_TRIED"
CANNOT_FIT = "CANNOT_FIT"
BASIC1 = "BASIC1"
M9 = "M9"
CORE = "LOI_MOI"
CORE_SLICE_SEC = 0.5      # lát đầu của lõi mới cho mỗi loại xe; đo 31/12/2026: lát này đã đoán đúng 180/200 đáp án 8 giây
CORE_CHECK_SEC = 0.5      # giờ chừa cuối ngân sách để luật của service kiểm phương án đủ kiện
CORE_SEED = 1


@dataclass
class TypeTrial:
    """Lần xếp thử một loại xe: `problem` là bài của chuyến trên xe đó."""
    key: Any
    problem: ProblemRequest
    result: str = NOT_TRIED
    placed: Optional[int] = None
    build: Optional[str] = None
    seconds: float = 0.0
    lm: Any = field(default=None, repr=False)        # bài của lmai và cách xếp tốt nhất đang có, cho lượt của lõi mới
    layout: Any = field(default=None, repr=False)

    @property
    def total(self) -> int:
        return len(self.problem.packages)


def order_key(vehicle: VehicleData, tie: Any = None) -> tuple:
    """Thứ tự "xe nhỏ hơn" (G12): thể tích lòng thùng, rồi tải trọng, rồi `tie` (mã / tên)."""
    volume = float(vehicle.inner_l) * float(vehicle.inner_w) * float(vehicle.inner_h)
    return (volume, float(vehicle.max_payload_kg), str(tie) if tie is not None else "")


def _confirmed_full(client, problem: ProblemRequest, res, end: float) -> Optional[bool]:
    """Phương án lmai đủ kiện có qua luật của service không. None: chưa kiểm xong (hết ngân sách)."""
    view = r3_plan.view_of_result(res)
    if view is None or not view.complete:
        return False
    return _service_accepts(client, problem, res, end)


def _service_accepts(client, problem: ProblemRequest, res, end: float) -> Optional[bool]:
    from app.service.optimize.lmai_builder import _to_placements

    if time.monotonic() >= end:
        return None
    layout, reason = client.evaluate_fixed_layout(problem, _to_placements(res), PlanAlgorithm.EP_DBLF.value,
                                                  deadline=end)
    if layout is None:
        if reason and "TIME_LIMIT" in str(reason):
            return None
        logger.warning("Gợi ý xe: luật của service từ chối phương án đủ kiện (%s)", reason)
        return False
    return len(layout.placements) == len(problem.packages)


def _basic1(trial: TypeTrial, client, end: float) -> None:
    from app.ml.lmai.deadline import BudgetExpired, budget
    from app.ml import lmai_worker

    lm = review3_plans.lm_problem(trial.problem)
    if r3_plan.unfit_reasons(lm):
        trial.result, trial.placed = CANNOT_FIT, 0
        return
    if not getattr(lm.vehicle, "door_declared", True):
        # Loại xe chưa khai cửa: bộ dựng lmai coi mọi phương án là không hợp lệ (DOOR_CONFIG_MISSING), còn job thật
        # chạy bộ dựng EP dự phòng — xếp thử ở đây không nói được gì: để "chưa xếp thử" (G5).
        return
    if not trial.problem.packages or time.monotonic() >= end:
        return
    t0 = time.monotonic()
    try:
        with budget(end):
            res = lmai_worker.build(lm, "EP-DBLF")
    except BudgetExpired:
        trial.seconds += time.monotonic() - t0
        return
    cut = False
    try:
        res, _ = r3_plan.improve_result(res, deadline=end)
    except BudgetExpired:     # bước 4.4 dừng giữa chừng: giữ bản dựng, nhưng lượt Basic-1 chưa trọn
        cut = True
    confirmed = _confirmed_full(client, trial.problem, res, end)
    trial.lm, trial.layout = lm, list(res.placements)
    trial.seconds += time.monotonic() - t0
    trial.build = BASIC1
    if confirmed:
        trial.result, trial.placed = FULL, trial.total
        return
    trial.result = SHORT
    if confirmed is None or cut:
        # Chưa kiểm xong bằng luật của service, hoặc hết ngân sách giữa bước 4.4: không nói "thiếu" khi chưa chạy trọn
        # lượt — cuối cùng thành "chưa xếp thử" (G5).
        trial.placed = None
    else:
        trial.placed = len(res.placements) if res.verdict.valid else 0


def _m9(trial: TypeTrial, client, end: float) -> None:
    from app.service.optimize.lmai_builder import build_layouts

    t0 = time.monotonic()
    built = build_layouts(trial.problem, client, end)
    layouts = list(built.layouts)
    if built.lm_results and time.monotonic() < end:
        try:
            layouts += review3_plans.improved_layouts(client, trial.problem, built, end)
        except Exception as exc:  # bước cải thiện hỏng không làm hỏng gợi ý
            logger.warning("Gợi ý xe: bước 4.4 của M9 lỗi: %s", exc)
    trial.seconds += time.monotonic() - t0
    best = max((len(layout.placements or []) for layout in layouts), default=None)
    if best is None:
        return
    trial.build = M9
    if best >= trial.total:
        trial.result, trial.placed = FULL, trial.total
    else:
        trial.placed = max(best, trial.placed if trial.placed is not None and trial.placed < trial.total else 0)


def _core_slice(trial: TypeTrial, client, slice_end: float, end: float, seed: int) -> bool:
    """Một lát của lõi mới cho một loại xe. Trả False khi lõi không chạy được (lượt 2 quay về M9)."""
    t0 = time.monotonic()
    ran, best = review3_core.probe(trial.lm, trial.layout, slice_end, seed)
    if ran and best is not None:
        trial.build, trial.layout = CORE, list(best.data.placements)
        accepted = _service_accepts(client, trial.problem, best.data, end) if best.complete else False
        if accepted:
            trial.result, trial.placed = FULL, trial.total
        elif best.complete:      # lmai nói đủ mà luật của service chưa nhận: không khẳng định gì (G5)
            trial.placed = None
        else:
            trial.placed = max(len(trial.layout), trial.placed or 0)
    trial.seconds += time.monotonic() - t0
    return ran


def _core_laps(trials: Sequence[TypeTrial], client, end: float) -> bool:
    """Lượt 2 bằng lõi mới: xoay vòng các loại còn thiếu, nhỏ trước, mỗi vòng một lát dài gấp đôi. Loại lớn hơn xe nhỏ nhất đã đủ
    chỉ được tìm khi không còn loại nào nhỏ hơn cần tìm. Trả False khi lõi không chạy được ngay từ lát đầu."""
    slice_sec, seed, ran = CORE_SLICE_SEC, CORE_SEED, False
    dropped: set[int] = set()
    while True:
        full = next((i for i, t in enumerate(trials) if t.result == FULL), len(trials))
        missing = [i for i, t in enumerate(trials) if t.result == SHORT and i not in dropped]
        todo = [i for i in missing if i < full] or missing
        if not todo:
            return True
        for i in todo:
            now = time.monotonic()
            if now + CORE_SLICE_SEC + CORE_CHECK_SEC > end:
                return True
            if not _core_slice(trials[i], client, min(now + slice_sec, end - CORE_CHECK_SEC), end, seed):
                if not ran:
                    return False
                dropped.add(i)
                continue
            ran = True
            if trials[i].result == SHORT and trials[i].placed is None:
                dropped.add(i)
        slice_sec, seed = 2 * slice_sec, seed + 1


def _core_allowed(algorithm_name: Optional[str]) -> bool:
    """Lần chạy thật của gói này có lõi mới không: chỉ chuỗi tìm kiếm của PRO / ULTIMATE gọi lõi (`review3_plans.run_chain`)."""
    return bool(settings.PACKING_LOI_MOI) and AlgorithmTierService.family_of(algorithm_name) != SubscriptionTier.BASIC.value


def try_vehicle_types(trials: Sequence[TypeTrial], client, end: float,
                      algorithm_name: Optional[str] = None) -> list[TypeTrial]:
    """Xếp thử các loại xe theo thứ tự đã cho (nhỏ trước), tới `end` (time.monotonic). Sửa và trả lại chính `trials`.
    `algorithm_name`: mã thuật toán của gói công ty, như của job; vắng hoặc lạ là BASIC."""
    trials = list(trials)
    for trial in trials:                         # lượt 1: Basic-1 cho mọi loại
        if time.monotonic() >= end:
            break
        _basic1(trial, client, end)
    core = _core_allowed(algorithm_name) and _core_laps(trials, client, end)
    for trial in trials:                         # lượt 2: M9 cho các loại còn thiếu, nhỏ trước
        if core or trial.result != SHORT:
            continue
        if time.monotonic() >= end:
            break
        _m9(trial, client, end)
    for trial in trials:
        if trial.result == SHORT and (trial.placed is None or trial.placed >= trial.total):
            # đủ kiện theo lmai mà luật của service chưa xác nhận: không khẳng định điều chưa đo (G5)
            trial.result, trial.placed = NOT_TRIED, None
    return trials


# ------------------------------------------------------------------------------------------------ dựng từ DB
def _vehicles(db, company_id: int, vehicle_ids: Sequence[int]):
    from sqlalchemy.orm import joinedload

    from app.entity.trip_model import Vehicle, VehicleType

    ids = [int(v) for v in vehicle_ids]
    rows = (db.query(Vehicle).options(joinedload(Vehicle.vehicle_type).selectinload(VehicleType.obstacles))
            .filter(Vehicle.id.in_(ids)).all())
    found = {v.id: v for v in rows}
    out = []
    for vid in ids:
        vehicle = found.get(vid)
        if (vehicle is None or vehicle.company_id is None or int(vehicle.company_id) != int(company_id)
                or vehicle.vehicle_type is None):
            raise AppException(ErrorCode.VEHICLE_NOT_FOUND)
        out.append(vehicle)
    return out


def suggest(db, runner, client, company_id: int, vehicle_ids: Sequence[int], trip_id: Optional[int] = None,
            requirement_ids: Optional[Sequence[int]] = None, time_budget_sec: Optional[float] = None,
            algorithm_name: Optional[str] = None) -> dict:
    """Lớp 2 cho một lời gọi của Java (mục 3.1). Bài dựng như job: `trip_id` → `runner.trip_cargo`, `requirement_ids` →
    `runner.requirement_cargo` (như khi các yêu cầu được đưa lần lượt vào một chuyến). `algorithm_name`: xem
    `try_vehicle_types`."""
    from app.entity.trip_model import Trip

    start = time.monotonic()
    budget = float(settings.R3_SUGGEST_BUDGET_SEC if time_budget_sec is None else time_budget_sec)
    vehicles = _vehicles(db, company_id, vehicle_ids)
    if trip_id is not None:
        trip = db.query(Trip).filter(Trip.id == int(trip_id)).first()
        if trip is None or trip.company_id is None or int(trip.company_id) != int(company_id):
            raise AppException(ErrorCode.TRIP_NOT_FOUND)
        stops, packages, warnings = runner.trip_cargo(int(trip_id), db)
    else:
        stops, packages, warnings = runner.requirement_cargo(requirement_ids, company_id, db)
    if not packages:
        raise ValueError("Không có kiện để xếp thử")
    by_type: dict[int, TypeTrial] = {}
    for vehicle in vehicles:
        vt = vehicle.vehicle_type
        if vt.id not in by_type:
            vd = runner.vehicle_data_of(vt)
            by_type[vt.id] = TypeTrial(vt.id, ProblemRequest(vehicle=vd, packages=packages, stops=stops,
                                                             data_warnings=warnings))
    # Dữ liệu đã đọc xong: trả kết nối trước phần tính (vài giây), như runner trước lượt giải.
    db.close()
    trials = sorted(by_type.values(), key=lambda t: order_key(t.problem.vehicle, t.key))
    end = start + max(0.0, budget)
    try_vehicle_types(trials, client, end, algorithm_name)
    results = []
    for vehicle in vehicles:
        t = by_type[vehicle.vehicle_type.id]
        results.append({"vehicle_id": int(vehicle.id), "result": t.result, "placed": t.placed, "total": t.total,
                        "build": t.build if t.result in (FULL, SHORT) else None,
                        "seconds": round(t.seconds, 3)})
    elapsed_ms = int((time.monotonic() - start) * 1000)
    logger.info("Gợi ý xe (%s): %d xe, %d loại, %d kiện, %d ms: %s", AlgorithmTierService.family_of(algorithm_name),
                len(vehicles), len(trials), len(packages), elapsed_ms,
                [(t.key, t.result, t.placed, t.build, round(t.seconds, 2)) for t in trials])
    return {"packing_checked": True, "elapsed_ms": elapsed_ms, "results": results}
