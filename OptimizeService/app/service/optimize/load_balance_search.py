"""Kiểm cả phương án (validate_plan) và bước nhận phương án của bộ dựng EP (LoadBalanceSearch).

Review 3: trọng tâm / tải trục không còn là luật, nên không còn bước "sửa cân bằng" (dời khối, xếp lại theo trọng tâm
đích) — LoadBalanceSearch chỉ kiểm đầu vào và kiểm phương án ban đầu một lần (fail-closed)."""
from __future__ import annotations

import logging
import math
import time

from app.config.settings import settings
from app.dto.optimization.engine.problem_request import ProblemRequest
from app.service.optimize.constraint_engine import ConstraintEngine
from app.service.optimize.unload_feasibility_validator import UnloadFeasibilityValidator

logger = logging.getLogger(__name__)


# The same whitelist and dimensions are used by initial packing and final validation.
from app.dto.optimization.engine.rotation_contract import matches_rotation


def center_of_mass(placements, packages_map):
    weight = sum(float(packages_map[str(p.package_id)].weight) for p in placements)
    if not weight:
        return None
    return tuple(sum(float(packages_map[str(p.package_id)].weight) * (float(getattr(p, axis))
                    + float(getattr(p, size)) / 2) for p in placements) / weight
                 for axis, size in (("x", "packed_l"), ("y", "packed_w"), ("z", "packed_h")))


def validate_plan(placements, vehicle, packages_map, deadline, *, unload_budget_sec=None):
    """Revalidate the entire geometry/stack graph, rotations, mass and actual unload sequence.
    Review 3: trọng tâm / tải trục chỉ là số tham khảo, không chặn phương án.

    unload_budget_sec caps this call's unload search; running out is a rejection (UNLOAD_TIME_LIMIT_REACHED),
    never an acceptance.
    """
    if time.monotonic() >= deadline:
        return ["OPTIMIZATION_TIME_LIMIT_REACHED"]
    ids = [str(p.package_id) for p in placements]
    if len(ids) != len(set(ids)) or any(key not in packages_map for key in ids):
        return ["INVALID_PACKAGE_PARTITION"]
    for i, placement in enumerate(placements):
        if time.monotonic() >= deadline:
            return ["OPTIMIZATION_TIME_LIMIT_REACHED"]
        package = packages_map[str(placement.package_id)]
        if not matches_rotation(package, placement, ConstraintEngine.EPSILON):
            return ["ORIENTATION_NOT_ALLOWED"]
        violations = ConstraintEngine.check_all(placement, {
            "vehicle": vehicle, "packages_map": packages_map,
            "existing_placements": placements[:i] + placements[i + 1:],
        })
        if violations:
            return list(dict.fromkeys(v.violation_code for v in violations))
    unload_deadline = deadline
    if unload_budget_sec is not None:
        unload_deadline = min(deadline, time.monotonic() + max(0.0, float(unload_budget_sec)))
    result = UnloadFeasibilityValidator.validate(placements, packages_map, vehicle, deadline=unload_deadline)
    if time.monotonic() >= deadline:
        return ["OPTIMIZATION_TIME_LIMIT_REACHED"]
    return [] if result.passed else [result.violation_code or "LIFO_BLOCKED"]


class LoadBalanceSearch:
    def __init__(self, problem: ProblemRequest, deadline: float):
        self.problem = problem
        self.vehicle = problem.vehicle
        self.packages = {str(p.id): p for p in problem.packages}
        self.deadline = deadline
        self.best_cog = None
        self.best_plan = []
        self.last_violations = []

    def best_plan_copy(self):
        """Return an isolated snapshot; callers cannot mutate the validated incumbent."""
        return [p.model_copy(deep=True) for p in self.best_plan]

    def validated_copy(self, placements):
        """Reuse validation only for the exact unchanged incumbent in this fixed problem."""
        if self.best_plan and placements == self.best_plan:
            return self.best_plan_copy()
        return None

    @staticmethod
    def _bounded():
        return bool(settings.LOAD_BALANCE_BOUNDED_ENABLED)

    def _initial_unload_budget(self):
        """Bounded mode: the constructor's plan may use a share of the pass time left (never less than the per-check
        cap). A large valid plan can need tens of seconds to prove unloadable, but so can an invalid one to prove it
        is not — an uncapped check would leave no time to fall back."""
        if not self._bounded():
            return None
        left = max(0.0, self.deadline - time.monotonic())
        return max(float(settings.LOAD_BALANCE_UNLOAD_CHECK_SEC), left * float(settings.LOAD_BALANCE_INITIAL_CHECK_RATIO))

    def _consider(self, placements, *, unload_budget_sec=None):
        """Only fully validated plans may be retained, including partial plans."""
        codes = validate_plan(placements, self.vehicle, self.packages, self.deadline, unload_budget_sec=unload_budget_sec)
        if codes:
            self.last_violations = codes
            return False
        if not placements:
            return False
        self.last_violations = []
        self.best_plan = [p.model_copy(deep=True) for p in placements]
        self.best_cog = center_of_mass(placements, self.packages)
        return True

    def input_violations(self):
        v = self.vehicle
        if any(not math.isfinite(float(getattr(v, field))) or float(getattr(v, field)) <= 0
               for field in ("inner_l", "inner_w", "inner_h", "max_payload_kg")):
            return ["INVALID_VEHICLE_DATA"]
        if v.door_w is None or v.door_h is None:
            return ["DOOR_CONFIG_MISSING"]
        if any(not math.isfinite(float(value)) or value <= 0 for value in (v.door_w, v.door_h)):
            return ["DOOR_CONFIG_INVALID"]
        # Review 3: tải trục không còn là luật cứng → xe không khai (hoặc khai sai) trục vẫn tối ưu được, chỉ không có
        # số tải trục. Lọt cửa vẫn là luật cứng (DOOR_CONFIG_* ở trên).
        for package in self.problem.packages:
            if any(not math.isfinite(float(value)) or value <= 0
                   for value in (package.l, package.w, package.h, package.weight)):
                return ["INVALID_PACKAGE_DATA"]
        # The existing heuristic does not implement pinned placement construction; never silently move a pin.
        if self.problem.pinned:
            return ["PINNED_PLACEMENT_UNSUPPORTED"]
        return []

    def improve(self, initial):
        """Kiểm phương án ban đầu một lần: hợp lệ (kể cả thiếu kiện) thì giữ, không thì rỗng."""
        if time.monotonic() >= self.deadline:
            self._log("time budget exhausted before check", ["OPTIMIZATION_TIME_LIMIT_REACHED"])
            return self.best_plan_copy()
        if self._consider(initial, unload_budget_sec=self._initial_unload_budget()) and len(initial) == len(self.packages):
            self._log("initial plan already satisfies all hard constraints", [])
            return initial
        self._log("initial plan checked", [] if self.best_plan else self.last_violations)
        return self.best_plan_copy()

    def _log(self, reason, violations):
        logger.info("[IMPROVEMENT] BestCOG_X=%s BestCOG_Y=%s Violations=%s Reason=%s",
                    self.best_cog[0] if self.best_cog else None,
                    self.best_cog[1] if self.best_cog else None, violations, reason)
