# Chép từ LoadMaster_AI/lmai/r3_core.py (E:/SEP490/LoadMaster_AI) để OptimizeService chạy suy luận Lumo — không sửa nội dung, sửa ở dự án gốc rồi chép lại.
"""Lõi xếp hàng mới cho Review 3 (KE-HOACH-NANG-CAP-XEP-DAY mục 2.2 và 2.3).

Lối vào công khai: `solve_core(problem, time_limit_s, seed=0, max_evals=None, pool=None, built=None, board=None) -> CoreResult`.

Một lời gọi chạy lần lượt: vài cách dựng khởi đầu bằng hạt nhân Numba (`r3_core_kernel`) → các bản dựng của gói Basic (sáu
bản dựng M9, mỗi bản đi tiếp qua bước 4.4) → beam search tới nửa ngân sách → SA tới hết ngân sách. Cách xếp nào cũng qua trọng
tài (`validate.py`) trước khi được chọn; phương án trả về là cái đứng đầu theo `r3_plan.compare_key` trong tất cả, nên không
kém bản dựng nào đã chạy. Bài lớn mà ít giờ thì không đủ chỗ cho cả sáu bản: `stats["basic"]` nói đã chạy trọn mấy bản.

Nơi gọi đã có sẵn các bản dựng Basic thì đưa vào `built`: trọng tài nhận bản nào thì lõi dùng luôn bản đó và không dựng lại,
nên ngân sách dành cho việc tìm mà kết quả vẫn không kém bản nào được nhận.
"""
from __future__ import annotations

import math
import threading
import time
from dataclasses import dataclass, field, replace
from typing import Any, Dict, List, Optional, Sequence, Tuple

from . import r3_core_kernel as K
from . import r3_core_model as M
from . import r3_plan as R
from .deadline import BudgetExpired, budget
from .problem import Obstacle, Package, Placement, Problem, Stop, Vehicle
from .r3_compact import job_sec
from .result import PlanResult
from .state import EPS
from .validate import Verdict, final_checks, input_violations, placement_violations, unload_check

ALGORITHM = "LOI-MOI"
STARTS = 12               # số cách dựng khởi đầu (`r3_core_kernel.fresh` có 12 kiểu)
START_SHARE = 0.30        # phần ngân sách tối đa cho các cách dựng khởi đầu
BEAM_SHARE = 0.75         # beam search chạy tới mốc này của ngân sách
SWAP_AT = (0.5, 0.6, 0.7, 0.8, 0.9)     # SA theo giờ: các mốc của ngân sách mà lượt chạy trao đổi qua `Board`
CHUNK_SEC = 0.02          # SA theo giờ: mỗi chặng dài khoảng chừng này tới ba lần chừng này
M9_SHARE = 0.25           # EP-DBLF luôn chạy; năm bản dựng M9 kia và bước 4.4 của chúng phải xong trước mốc này
M9_COST = 12.0            # cả sáu bản dựng M9 tốn chừng 12 lần một bản EP-DBLF
CHECK_SEC = 5e-6          # giây trọng tài kiểm một cách xếp n kiện: CHECK_SEC * n^2, dùng tới khi có số đo thật
CHECKS_LEFT = 4.0         # cuối giờ chừa đủ cho bốn lần trọng tài kiểm
LATE_SEC = 0.25           # lần kiểm cuối được lấn quá hạn chừng này; chưa xong thì bỏ, không trả cách xếp chưa kiểm
LAST_SEC = 1.0            # nhiều lời gọi cùng lúc: bản tốt nhất của mỗi lời gọi được lấn thêm, mỗi lời gọi kia LATE_SEC, tối đa chừng này
PLANS_SEC = 1.0           # hết giờ mà chưa đủ ba phương án đủ kiện: được lấn thêm chừng này để kiểm nốt, rồi tìm nốt
PLANS_SHARE = 0.25        # nhưng không quá chừng này của ngân sách

_REFEREE = threading.Lock()     # trọng tài là Python thuần: nhiều lời gọi cùng kiểm chỉ giành GIL, nên kiểm lần lượt
_COUNT = threading.Lock()
_running = 0                    # số lời gọi `solve_core` đang chạy trong tiến trình này


@dataclass
class CoreResult:
    """Kết quả của lõi. `placements` theo thứ tự đặt (kiện đỡ luôn đứng trước kiện nằm trên), đúng kiểu `r3_plan.view_of`
    nhận. `valid`: có kiện và trọng tài (`final_checks`) nhận, tính cả dữ liệu nhập của bài. `complete`: hợp lệ và xếp đủ mọi
    kiện. `evals`: số lần dựng trọn một cách xếp. `wall_s` / `cpu_s`: giờ đồng hồ và giờ CPU của lời gọi, không gồm thời gian
    biên dịch.

    `stats`: `source` (bản dựng nào thắng), `stop` (vì sao dừng: "evals" đủ số lượt, "time" hết giờ, "full" đủ kiện khi gọi với
    `until_full`, "done" không còn gì để tìm, "input" bài nhập sai nên không xếp), `input` (mã lỗi dữ liệu nhập của
    trọng tài, có mã thì `valid` luôn False),
    `rejected` (số cách xếp của hạt nhân bị trọng tài bác, phải là 0), `seconds` và `evals` (giờ và số lượt dựng của từng phần),
    `skipped` (số cách xếp hạt nhân giữ mà không kịp hỏi trọng tài), `lost` (có khi cách tốt nhất của hạt nhân nằm trong số đó),
    `beam_width`, `beam_rounds` (bề rộng lớn nhất và số vòng của beam search), `basic` (bao nhiêu trong sáu bản dựng của gói
    Basic đã chạy trọn cả bước 4.4: đủ 6 thì kết quả chắc chắn không kém gói Basic). Khi nơi gọi đưa `built` thì có thêm
    `built` (số bản trọng tài nhận), `built_rejected` (số bản bị bác), `built_skipped` (số bản chưa hỏi vì hết phần giờ dành
    cho việc này; bản tốt nhất luôn được hỏi trước)."""
    placements: List[Placement]
    complete: bool
    evals: int
    wall_s: float
    cpu_s: float
    valid: bool = False
    unplaced: List[str] = field(default_factory=list)
    stats: Dict[str, Any] = field(default_factory=dict)


# ------------------------------------------------------------------------------------------------ dừng đúng giờ
class Board:
    """Chỗ các lượt chạy cùng lúc trên **một** bài gặp nhau: giữ cách dựng tốt nhất từ trước tới giờ. Lượt đang hơn thì ghi lên,
    lượt đang kém thì nhận về và SA đi tiếp từ đó, nên cuối giờ cả nhóm cùng đào sâu một chỗ tốt thay vì mỗi lượt một chỗ."""

    def __init__(self):
        self.lock = threading.Lock()
        self.problem: Optional[Problem] = None
        self.cost, self.gene, self.rows = math.inf, [], None

    def bind(self, problem: Problem) -> None:
        with self.lock:
            if self.problem is None:
                self.problem = problem
            if self.problem is not problem:
                raise ValueError("board đang phục vụ một bài khác")

    def swap(self, P, H) -> None:
        count, cost = int(H.count[K.BEST]), float(H.val[K.BEST_COST])
        with self.lock:
            if cost < min(self.cost, K.INF) - 1e-9:
                self.cost, self.gene, self.rows = cost, [a.copy() for a in H.best], H.rows[K.BEST, :count].copy()
            elif self.cost < cost - 1e-9:
                for mine, best in zip(H.best, self.gene):
                    mine[...] = best
                H.count[K.BEST] = len(self.rows)
                H.rows[K.BEST, :len(self.rows)] = self.rows
                H.val[K.BEST_COST] = self.cost
                K.back_to_best(P, H)


class _Alarm:
    """Bật cờ dừng của hạt nhân đúng lúc `deadline` (time.monotonic), kể cả khi hạt nhân đang giữa một lượt dựng."""

    def __init__(self, flag, deadline: float):
        self.flag, self.deadline, self.timer = flag, deadline, None

    def _ring(self) -> None:
        self.flag[0] = 1

    def __enter__(self) -> "_Alarm":
        left = self.deadline - time.monotonic()
        self.flag[0] = 1 if left <= 0.0 else 0
        if 0.0 < left < threading.TIMEOUT_MAX:
            self.timer = threading.Timer(left, self._ring)
            self.timer.daemon = True
            self.timer.start()
        return self

    def __exit__(self, *_) -> None:
        if self.timer is not None:
            self.timer.cancel()
            self.timer.join()              # chuông vừa reo cũng phải xong ở đây, không rơi sang phần sau
        self.flag[0] = 0


# ------------------------------------------------------------------------------------------------ trọng tài
def _unasked(problem: Problem) -> List[str]:
    """Số mà trọng tài không hỏi ở lối vào. Tải đè, vật cản, chỗ ghim là NaN thì mọi phép so của nó đều sai, nên luật bị bỏ
    qua và cách xếp quá tải vẫn ra hợp lệ: chặn ở đây. Điểm giao, mã trùng và cửa lớn hơn lòng thùng thì nó bác từng phương
    án (`unload_check`): nói ngay bằng đúng mã đó, khỏi xếp uổng công."""
    v, packages = problem.vehicle, problem.packages
    spots = [a for q in getattr(problem, "pinned", None) or [] for a in (q.x, q.y, q.z, q.packed_l, q.packed_w, q.packed_h)]
    if any(map(M.not_a_box, v.obstacles)):
        return ["INVALID_VEHICLE_DATA"]
    if any(map(M.bad_load_limit, packages)) or not all(map(math.isfinite, spots)):
        return ["INVALID_PACKAGE_DATA"]
    if (any(map(M.bad_stop, packages)) or len({p.id for p in packages}) < len(packages)
            or v.door_w > v.inner_w + EPS or v.door_h > v.inner_h + EPS):
        return ["INVALID_UNLOAD_DATA"]
    return []


def _wrong_input(problem: Problem) -> List[str]:
    """Mã lỗi dữ liệu nhập (đúng mã của trọng tài) khiến lõi không xếp gì: xe, cửa, kiện chưa khai, không phải số, vô cực, âm
    hoặc bằng 0. Hạt nhân so sánh bằng số thực, và so sánh với NaN luôn sai, nên dữ liệu như vậy không được đi vào đó.

    Riêng kiện nặng đúng 0 kg vẫn xếp để người dùng xem, nhưng `valid` vẫn False. Bài có kiện ghim thì không có ngoại lệ này:
    nhánh cũ chia cho tổng khối lượng."""
    if getattr(problem, "pinned", None):
        return input_violations(problem) or _unasked(problem)
    weighed = [replace(p, weight=1.0) if p.weight == 0 else p for p in problem.packages]
    return input_violations(replace(problem, packages=weighed)) or _unasked(problem)


def _judge(problem: Problem, placements: List[Placement]) -> Verdict:
    """`final_checks` của trọng tài. Trọng tâm chia cho tổng khối lượng, nên khi tổng của các kiện đã xếp đúng bằng 0 thì hỏi
    riêng dữ liệu vào, các luật xếp và việc dỡ."""
    weight = {p.id: p.weight for p in problem.packages}
    if not placements or sum(weight[p.package_id] for p in placements) != 0.0:
        return final_checks(problem, placements)
    wrong, broken, code = input_violations(problem), placement_violations(problem, placements), unload_check(problem, placements)
    return Verdict(valid=not wrong and not broken and code is None, placement_violations=broken, unload_ok=code is None,
                   unload_code=code, input_violations=wrong, balance_hard=False)


def _sound(problem: Problem, res: PlanResult) -> bool:
    """Cách xếp đúng mọi luật, đáng để xem. CHƯA phải hợp lệ: `verdict.valid` còn hỏi dữ liệu nhập (kiện 0 kg là nhập sai).

    `final_checks` chỉ hỏi chồng xếp và việc dỡ; tải trọng, cửa, hướng đặt, tổng tải đè thì chuỗi cũ tự giữ lúc dựng. Ở đây hỏi
    đủ, xếp theo z để kiện đỡ luôn đứng trước kiện nằm trên."""
    if not res.placements or res.verdict.placement_violations or not res.verdict.unload_ok:
        return False
    return not placement_violations(problem, sorted(res.placements, key=lambda p: p.z))


# ------------------------------------------------------------------------------------------------ một lời gọi
class _Job:
    def __init__(self, problem: Problem, enc: M.Encoded, limit: float, seed: int, max_evals: Optional[int],
                 pool: Optional[R.PlanPool], begin: float, board: Optional[Board] = None, until_full: bool = False):
        self.problem, self.enc, self.P = problem, enc, enc.P
        self.begin, self.limit, self.deadline = begin, limit, begin + limit
        self.max_evals, self.pool, self.board, self.until_full = max_evals, pool, board, until_full
        self.S = M.new_state(enc.P)
        self.H = M.new_search(enc.P, seed, enc.scale)
        M.require_room(enc.P, self.S)
        self.n = len(problem.packages)
        self.check_sec = CHECK_SEC * self.n * self.n
        self.results: List[Tuple[str, R.PlanView]] = []
        self.seen = set()
        self.stats: Dict[str, Any] = {"rejected": 0, "stop": "done", "seconds": {}, "evals": {}, "basic": 0}

    # -------------------------------------------------------------- ngân sách
    @property
    def evals(self) -> int:
        return int(self.H.num[K.EVALS])

    def stop(self) -> float:
        """Lúc phải ngừng tìm để các cách xếp tốt nhất còn kịp qua trọng tài. Các lời gọi cùng lúc thường hết giờ cùng lúc và
        phải kiểm lần lượt, nên chừa đủ cho tất cả."""
        left = max(self.deadline - time.monotonic(), 0.0)
        return self.deadline - min(CHECKS_LEFT * self.check_sec * max(_running, 1) + 0.02, 0.5 * left)

    def over(self, share: float) -> bool:
        """Đã dùng hết `share` ngân sách. Theo số lượt thì không hỏi đồng hồ, để cùng số lượt luôn ra cùng kết quả."""
        if self.S.halt[0]:
            return True
        if self.max_evals is not None:
            return self.evals >= max(1, int(share * self.max_evals))
        return time.monotonic() >= self.begin + share * self.limit

    def found_all(self) -> bool:
        """Lời gọi chỉ tìm cách xếp đủ kiện (`until_full`) và đã có."""
        return self.until_full and bool(K.full(self.P, self.H))

    # -------------------------------------------------------------- các phần của một lời gọi
    def run(self) -> None:
        self.timed("starts", self.starts)
        self.timed("check", lambda: self.harvest((K.SHORT,)))       # bản dự phòng, và đo giờ của trọng tài
        if int((self.P.nrot > 0).sum()) > 1:
            if not self.stats.get("built"):
                self.timed("basic", self.basic)
            self.timed("beam", self.beam)
            self.timed("anneal", self.anneal)
            enough = self.max_evals is not None and self.evals >= self.max_evals
            self.stats["stop"] = "full" if self.found_all() else "evals" if enough else "time"
        self.timed("check", lambda: self.harvest((K.SHORT, K.GROUPED, K.LOWEST)))
        self.timed("check", self.next_best)
        self.timed("more", self.more_plans)

    def timed(self, name: str, part) -> None:
        t0, first = time.perf_counter(), self.evals
        part()
        for table, much in (("seconds", time.perf_counter() - t0), ("evals", self.evals - first)):
            self.stats[table][name] = self.stats[table].get(name, 0) + much

    def attempt(self, kind: int) -> None:
        K.fresh(self.P, self.H, self.H.new, kind)
        K.try_gene(self.P, self.S, self.H, self.H.new, K.INF)

    def starts(self) -> None:
        with _Alarm(self.S.halt, self.stop()):
            for kind in range(STARTS):
                self.attempt(kind)
                if self.over(START_SHARE):
                    break

    def beam(self) -> None:
        """Beam search từ cách dựng tốt nhất đang có tới mốc `BEAM_SHARE` của ngân sách."""
        if self.over(BEAM_SHARE):
            return
        until = 1 << 62 if self.max_evals is None else max(1, int(BEAM_SHARE * self.max_evals))
        with _Alarm(self.S.halt, min(self.stop(), self.begin + BEAM_SHARE * self.limit)):
            K.beam(self.P, self.S, self.H, M.new_beam(self.P, self.S), until, self.until_full)
        self.stats["beam_width"], self.stats["beam_rounds"] = int(self.H.num[K.WIDE]), int(self.H.num[K.ROUNDS])

    def anneal(self) -> None:
        """SA từ cách tốt nhất đang có tới hết ngân sách. Nhiệt độ giảm theo phần ngân sách đã tiêu: có `max_evals` thì theo số
        lượt, gọi một mạch; không thì theo giờ, gọi từng chặng `CHUNK_SEC` để đọc lại đồng hồ, và gặp các lượt khác ở `board`
        tại các mốc `SWAP_AT`."""
        if self.over(1.0):
            return
        with _Alarm(self.S.halt, self.stop()):
            if self.max_evals is not None:
                K.anneal(self.P, self.S, self.H, 0.0, 1.0 / self.max_evals, self.max_evals, self.until_full)
                return
            step, marks = 1, list(SWAP_AT) if self.board is not None else []
            while not self.over(1.0) and not self.found_all():
                now = (time.monotonic() - self.begin) / self.limit
                if marks and now >= marks[0]:
                    del marks[0]
                    self.board.swap(self.P, self.H)
                t0 = time.perf_counter()
                K.anneal(self.P, self.S, self.H, now, 0.0, self.evals + step, self.until_full)
                spent = time.perf_counter() - t0
                if spent < CHUNK_SEC:
                    step *= 2
                elif spent > 3.0 * CHUNK_SEC:
                    step = max(1, step // 2)

    def basic(self) -> None:
        """Các bản dựng của gói Basic: sáu bản M9, mỗi bản đi tiếp qua bước 4.4, bản tốt nhất trước, như `r3_plan.solve`.
        Dừng theo giờ thì EP-DBLF luôn có mặt, năm bản kia chỉ chạy khi chắc xong trước mốc `M9_SHARE`, để việc tìm còn giờ.
        Bài có kiện 0 kg thì bỏ qua: nhánh cũ coi đó là dữ liệu sai."""
        if min(p.weight for p in self.problem.packages) <= 0.0:
            return
        stop, by_evals = self.stop(), self.max_evals is not None
        mark = stop if by_evals else min(stop, self.begin + M9_SHARE * self.limit)
        t0 = time.perf_counter()
        built = R._build(self.problem, "ep-dblf", stop)[0]
        if by_evals or time.monotonic() + M9_COST * (time.perf_counter() - t0) < mark:
            built += [b for b in R._build(self.problem, "sa", mark)[0] if b[0] != "EP-DBLF"]
        for name, res, _ in built:
            self.offer(name, res)
        last = stop if by_evals else min(stop, time.monotonic() + job_sec())
        for name, res, _ in sorted(built, key=lambda b: R.compare_key(R.view_of_result(b[1]))):
            until = last if name == "EP-DBLF" else min(last, mark)
            if time.monotonic() >= until:
                continue
            better, _ = R.improve_result(res, *R._improve_switches(), until)
            if better is not res:
                self.offer(name + "+4.4", better)
            self.stats["basic"] += time.monotonic() < until

    def given(self, built: Sequence[Any]) -> None:
        """Các bản dựng nơi gọi đưa sẵn. Chỉ lấy chỗ đặt: trọng tài phán lại từ đầu, không tin cờ nào đi kèm.

        Bản tốt nhất được hỏi trước. Đã nhận một bản thì các bản sau chỉ được hỏi tới mốc `M9_SHARE` của ngân sách: chúng
        không hơn bản đã nhận, chỉ góp thêm cách xếp cho `pool`. Chạy theo số lượt thì hỏi đủ, như `basic`."""
        rows = []
        mark = self.begin + (M9_SHARE if self.max_evals is None else 1.0) * self.limit
        self.stats.update(built=0, built_rejected=0, built_skipped=0)
        for i, layout in enumerate(built):
            placements = self.layout_of(layout)
            if placements is None:
                self.stats["built_rejected"] += 1
            elif placements:
                rows.append((R.compare_key(R.view_of(self.problem, placements, True)), i, placements))
        rows.sort(key=lambda row: row[:2])
        for k, (_, i, placements) in enumerate(rows):
            late = self.stats["built"] and time.monotonic() + self.check_sec > mark
            answer = None if late else self.judged(f"built-{i}", placements)
            if answer is None:
                self.stats["built_skipped"] = len(rows) - k
                return
            res, sound = answer
            self.stats["built" if sound else "built_rejected"] += 1
            if sound:
                self.take(res.algorithm, res)

    def layout_of(self, layout: Any) -> Optional[List[Placement]]:
        """Chỗ đặt của một bản dựng đưa sẵn (`PlanResult`, hay một dãy `Placement`), kiện đỡ đứng trước kiện nằm trên. None khi
        đó không phải cách xếp của bài này: mã kiện lạ, một kiện nằm hai chỗ, toạ độ không phải số."""
        placements = list(getattr(layout, "placements", layout))
        ids = {p.package_id for p in placements}
        sizes = [a for p in placements for a in (p.x, p.y, p.z, p.packed_l, p.packed_w, p.packed_h)]
        known = ids <= {p.id for p in self.problem.packages}
        if not known or len(ids) < len(placements) or not all(map(math.isfinite, sizes)):
            return None
        return sorted(placements, key=lambda p: p.z)

    # -------------------------------------------------------------- chọn
    def judged(self, name: str, placements: List[Placement], extra: float = 0.0) -> Optional[Tuple[PlanResult, bool]]:
        """Cách xếp kèm phán quyết của trọng tài, và nó có đúng mọi luật không. None khi hết giờ giữa chừng: chưa kiểm xong
        thì không dùng. Lần kiểm này cho số đo thật để ước lượng các lần sau. `extra`: số giây được lấn thêm quá hạn."""
        end = self.deadline + LATE_SEC + extra
        if not _REFEREE.acquire(timeout=min(max(end - time.monotonic(), 0.0), threading.TIMEOUT_MAX)):
            return None
        t0 = time.perf_counter()
        try:
            with budget(end):
                res = PlanResult(name, self.problem, placements, self.missing(placements), _judge(self.problem, placements),
                                 time.monotonic() - self.begin)
                sound = _sound(self.problem, res)
        except BudgetExpired:
            return None
        finally:
            _REFEREE.release()
        self.check_sec = (time.perf_counter() - t0) * (self.n / len(placements)) ** 2
        return res, sound

    def offer(self, name: str, res: PlanResult) -> bool:
        """Đưa một phương án đã qua trọng tài vào vòng chọn. Trả False khi trọng tài bác."""
        sound = _sound(self.problem, res)
        if sound:
            self.take(name, res)
        return sound

    def take(self, name: str, res: PlanResult) -> None:
        view = R.view_of_result(res)
        self.results.append((name, view))
        if self.pool is not None and view.valid:
            self.pool.add(view)

    def harvest(self, slots: Sequence[int]) -> None:
        """Đưa các cách xếp hạt nhân đang giữ qua trọng tài. Sắp hết giờ mà đã có cái để trả thì bỏ phần còn lại; riêng cách
        tốt nhất được lấn thêm khi phải chờ các lời gọi khác kiểm xong, vì bỏ nó là mất cả lần tìm, và cách xếp đủ kiện được lấn
        thêm `grace` khi chưa đủ ba phương án."""
        for slot in slots:
            rows = self.H.rows[slot, :self.H.count[slot]]
            mark = rows.tobytes()
            if len(rows) == 0 or mark in self.seen:
                continue
            top = slot in (K.SHORT, K.BEST)
            extra = min(LATE_SEC * max(_running - 1, 0), LAST_SEC) if top else 0.0
            if len(rows) == self.n:
                extra = max(extra, self.grace())
            late = self.results and time.monotonic() + self.check_sec > self.deadline + extra
            answer = None if late else self.judged(ALGORITHM, M.placements_of(self.problem, self.enc, rows), extra)
            if answer is None:
                self.stats["skipped"] = self.stats.get("skipped", 0) + 1
                if top:
                    self.stats["lost"] = True
                if late:
                    continue
                return
            if top:
                self.stats.pop("lost", None)
            self.seen.add(mark)
            if answer[1]:
                self.take(ALGORITHM, answer[0])
            else:
                self.stats["rejected"] += 1
                if slot == K.SHORT:
                    self.harvest((K.BEST,))

    def next_best(self) -> None:
        """Hai tiêu chí chọn trùng một cách xếp thì đưa thêm hạng nhì, hạng ba của tiêu chí bị trùng qua trọng tài. Vẫn chưa đủ
        ba phương án thì tới các cách hoà khoá ở ngăn dự phòng."""
        if self.pool is None:
            return
        first = {R.GOM_DIEM_GIAO: K.GROUPED, R.VUNG_NHAT: K.LOWEST}
        for rank in range(1, K.RANKS):
            own = {c.name for c in self.pool.select() if not c.alternative}
            self.harvest([slot + rank for name, slot in first.items() if name not in own])
        for slot in range(K.SPARE, K.SLOTS):
            if self.lacking():
                self.harvest((slot,))

    def lacking(self) -> bool:
        """Bộ giữ của nơi gọi (`pool`) chưa đủ số phương án nơi gọi cần."""
        return self.pool is not None and len(self.pool.select()) < self.pool.wanted

    def grace(self) -> float:
        """Số giây được lấn quá hạn để có đủ ba phương án; đủ rồi thì 0."""
        return min(PLANS_SEC, PLANS_SHARE * self.limit) if self.lacking() else 0.0

    def more_plans(self) -> None:
        """Hết giờ mà hạt nhân cũng chưa gặp đủ ba cách xếp đủ kiện khác nhau thì tìm nốt quanh cách tốt nhất, từng lượt một, tới
        khi đủ hoặc hết `grace`. Cách tốt nhất chưa đủ kiện thì thôi; theo số lượt thì không tìm thêm, để số lượt là trần thật.
        Lượt dừng trước hạn (`until_full`, bài một kiện) thì `grace` tính từ lúc dừng: hạn có khi còn cả phút."""
        if self.max_evals is not None or self.H.count[K.BEST] < self.n:
            return
        slots = [s for s in range(K.SLOTS) if s not in (K.CUR, K.BEST, K.SHORT)]
        begin = min(self.deadline, time.monotonic())
        while self.lacking():
            end = begin + self.grace() - self.check_sec        # chừa giờ kiểm cách xếp vừa gặp
            if time.monotonic() >= end:
                return
            with _Alarm(self.S.halt, end):
                self.nearby()
            self.harvest(slots)

    def nearby(self) -> None:
        """Một lượt dựng lại phần cuối của cách tốt nhất theo một cách dựng mới. Số kiện dựng lại theo thang luỹ thừa từ một tới
        cả bài: dựng lại ít thì nhanh và dễ đủ kiện, dựng lại nhiều thì dễ ra cách khác hẳn. SA mất gấp nhiều lần thời gian này,
        vì nó dựng lại nửa thùng mỗi lượt."""
        P, S, H = self.P, self.S, self.H
        K.fresh(P, H, H.new, 1 + K.below(H.rng, 1 << 20))
        K.reset(P, S, H.new.g)
        K.replay(P, S, H, K.BEST, self.n - int(self.n ** K.rnd(H.rng)))
        K.finish(P, S, H, H.new, K.INF)

    def missing(self, placements: Sequence[Placement]) -> List[str]:
        placed = {p.package_id for p in placements}
        return [p.id for p in self.problem.packages if p.id not in placed]

    def result(self, cpu: float) -> CoreResult:
        """`valid` và `complete` là phán quyết của trọng tài về đúng phương án được chọn, không suy từ số kiện đã xếp."""
        best = R.argbest([view for _, view in self.results])
        self.stats["source"], view = self.results[best] if best >= 0 else ("", None)
        self.stats["cost"] = float(self.H.val[K.BEST_COST])
        self.stats["input"] = input_violations(self.problem)
        placements = list(view.data.placements) if view else []
        return CoreResult(placements, bool(view and view.complete), self.evals, time.monotonic() - self.begin,
                          time.thread_time() - cpu, bool(view and view.valid), self.missing(placements), self.stats)


# ------------------------------------------------------------------------------------------------ biên dịch trước
_WARM_LOCK = threading.Lock()
_WARM = False


def _warm_problem() -> Problem:
    veh = Vehicle(inner_l=300, inner_w=200, inner_h=200, max_payload_kg=5000, door_w=190, door_h=190)
    veh.obstacles = [Obstacle(0, 0, 0, 40, 30, 20, load_bearing=True)]
    pk = [Package(id=f"K{i}", l=60 + i, w=50, h=40, weight=10.0, stop_index=1 + i % 2, allowed_rotations=list(range(6)))
          for i in range(8)]
    return Problem(veh, pk, [Stop(id="1", sequence=1), Stop(id="2", sequence=2)], physics_v2=True, review3=True)


def warm_up() -> float:
    """Biên dịch hạt nhân (lần đầu của máy) hoặc nạp bản đã biên dịch từ đĩa. Trả số giây; đã xong từ trước thì trả 0.

    `solve_core` tự gọi trước khi bấm giờ. Dịch vụ nên gọi lúc khởi động để yêu cầu đầu tiên không phải chờ."""
    global _WARM
    with _WARM_LOCK:
        if _WARM:
            return 0.0
        t0 = time.perf_counter()
        problem = _warm_problem()
        enc = M.encode(problem)
        job = _Job(problem, enc, math.inf, 0, 60, None, time.monotonic())
        job.starts()
        job.beam()
        job.anneal()
        _WARM = True
        return time.perf_counter() - t0


# ------------------------------------------------------------------------------------------------ lối vào
def may_hold_all(problem: Problem) -> bool:
    """False khi chắc chắn không cách nào xếp đủ kiện: tổng thể tích hay khối lượng quá sức xe, hoặc có kiện không hướng nào
    vào được thùng. Còn lại là True, chưa chắc đã có lời giải."""
    v, packages = problem.vehicle, problem.packages
    if (sum(p.l * p.w * p.h for p in packages) > v.inner_l * v.inner_w * v.inner_h + EPS
            or sum(p.weight for p in packages) > v.max_payload_kg + EPS):
        return False
    enc = M.encode(problem)
    return not enc.dead and bool((enc.P.nrot > 0).all())


def _old_branch(problem: Problem, limit: float, seed: int, max_evals: Optional[int], pool: Optional[R.PlanPool],
                begin: float, cpu: float) -> CoreResult:
    """Bài có kiện ghim: lõi mới không nhận, chạy chuỗi Ultimate của nhánh cũ."""
    spare = R.TIM_DON_SEC if R.chain_improve_on() else 0.0
    stop = None if limit == math.inf else begin + max(limit - spare, 0.5 * limit)
    sol = R.solve(problem, "lumo-u", deadline=stop, max_evals=max_evals, seed=seed, metrics=False, plan_pool=pool,
                  build_deadline=stop)
    view = R.view_of_result(sol.best) if sol.best is not None and _sound(problem, sol.best) else None
    placements = list(sol.best.placements) if view else []
    placed = {p.package_id for p in placements}
    unplaced = [p.id for p in problem.packages if p.id not in placed]
    return CoreResult(placements, bool(view and view.complete), len(sol.built), time.monotonic() - begin,
                      time.thread_time() - cpu, bool(view and view.valid), unplaced,
                      {"source": "nhánh cũ", "rejected": 0, "input": []})


def solve_core(problem: Problem, time_limit_s: float, seed: int = 0, max_evals: Optional[int] = None,
               pool: Optional[R.PlanPool] = None, built: Optional[Sequence[Any]] = None,
               board: Optional[Board] = None, until_full: bool = False) -> CoreResult:
    """Xếp `problem` (phải bật `review3`) trong `time_limit_s` giây.

    `max_evals`: dừng sau chừng ấy lượt dựng; khi đó cùng bài, cùng `seed`, cùng `max_evals` cho kết quả giống hệt, miễn là
    `time_limit_s` (vẫn là trần cứng; None = không trần) không chặn trước — `stats["stop"]` nói vì sao dừng. `pool` nhận mọi
    phương án hợp lệ đã qua trọng tài.

    `built`: các bản dựng Basic nơi gọi đã có (mỗi bản là một `PlanResult` hay một dãy `Placement`). Trọng tài nhận bản nào thì
    bản đó vào vòng chọn và vào `pool`, lõi không dựng lại, và kết quả không kém bản nào được nhận. Không đưa bản nào, hay
    không bản nào được nhận, thì lõi tự dựng. Bài có kiện ghim chạy nhánh cũ, không dùng `built`.

    `board`: các lượt chạy cùng lúc trên cùng bài (cùng một đối tượng `problem`) dùng chung một `Board` thì trao nhau cách dựng
    tốt nhất ở nửa sau. Chỉ có tác dụng khi dừng theo giờ; có `max_evals` thì bỏ qua, để kết quả vẫn tất định.

    `until_full`: dừng ngay khi có cách xếp đủ mọi kiện (`stats["stop"]` là "full"), không dùng giờ còn lại để làm đẹp.

    Bài nhập sai (`_wrong_input`: xe, cửa, kiện, tải đè, vật cản, điểm giao không phải số, âm, chưa khai) thì trả `valid=False`,
    không xếp kiện nào và nói mã ở `stats["input"]`, như backend trả 0 chỗ đặt. Bài hạt nhân không nhận được (quá nhiều hộp,
    quá lớn: `r3_core_model.encode`) thì `ValueError`."""
    if not getattr(problem, "review3", False):
        raise ValueError("solve_core chỉ chạy dưới Review 3 (problem.review3)")
    limit = math.inf if time_limit_s is None else float(time_limit_s)
    if math.isnan(limit) or (limit == math.inf and max_evals is None):
        raise ValueError("time_limit_s phải là một số giây khi không có max_evals")
    if max_evals is not None and max_evals < 1:
        raise ValueError("max_evals phải từ 1 trở lên")
    if board is not None:
        board.bind(problem)
    wrong = _wrong_input(problem)
    if wrong:
        return CoreResult([], False, 0, 0.0, 0.0, False, [p.id for p in problem.packages],
                          {"rejected": 0, "source": "", "stop": "input", "input": wrong})
    warm_up()
    begin, cpu = time.monotonic(), time.thread_time()
    if getattr(problem, "pinned", None):
        return _old_branch(problem, limit, seed, max_evals, pool, begin, cpu)
    if not problem.packages:
        return CoreResult([], False, 0, 0.0, 0.0, False, [], {"rejected": 0, "source": "", "stop": "done", "input": []})
    enc = M.encode(problem)
    global _running
    with _COUNT:
        _running += 1
    try:
        job = _Job(problem, enc, limit, seed, max_evals, pool, begin, board, until_full)
        if built:
            job.timed("built", lambda: job.given(built))
        if not enc.dead and int(enc.P.nrot.max()) > 0:
            job.run()
        return job.result(cpu)
    finally:
        with _COUNT:
            _running -= 1
