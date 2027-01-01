
from typing import Optional

from pydantic import field_validator
from pydantic_settings import BaseSettings, SettingsConfigDict


class Settings(BaseSettings):
    # Cùng biến và cùng mặc định với LoadMasterService: DATABASE_URL dạng JDBC (jdbc:postgresql://...) hoặc
    DATABASE_URL: str = "jdbc:postgresql://localhost:5432/loadmaster"
    POSTGRES_USER: Optional[str] = None
    POSTGRES_PASSWORD: Optional[str] = None

    OPTIMIZATION_LIFECYCLE_V2_ENABLED: bool = False
    OPTIMIZATION_LEASE_SECONDS: int = 30
    OPTIMIZATION_HEARTBEAT_SECONDS: int = 5
    OPTIMIZATION_EXECUTION_GRACE_SECONDS: int = 300

    # Review 3 (KE-HOACH-CODE-LAI-REVIEW3, spec SPEC-XEP-HANG-REVIEW3): luật cứng của bộ tối ưu — trọng tâm / tải trục chỉ
    # là số tham khảo (không chặn phương án, xe không khai trục vẫn tối ưu được); tải chồng so kg (tải trên tối đa của
    # kiện, kiện dễ vỡ không nhận tải); đỡ đáy cố định 0,70; không áp lực kg/m², tải sàn, số tầng, kiện bắt buộc, độ ưu
    # tiên, mức dễ vỡ 0–5. Từ giai đoạn 7 (mục 13 bước 5) là đường chạy duy nhất: đường trước
    # Review 3 đã gỡ, nên đặt PACKING_REVIEW3=false là lỗi lúc khởi động. Biến giữ lại
    # vì LoadMasterService đọc cùng tên (loadmaster.packing.review3).
    PACKING_REVIEW3: bool = True

    APP_NAME: str = "OptimizeService"
    APP_ENV: str = "development"
    APP_PORT: int = 8000

    # Origin được gọi API (CORS), ngăn bằng dấu phẩy. Cùng tên biến với Spring Boot; vắng thì FRONTEND_URL,
    # vắng nốt thì web chạy ở máy dev.
    CORS_ALLOWED_ORIGINS: Optional[str] = None
    FRONTEND_URL: str = "http://localhost:5173"
    # /docs, /redoc, /openapi.json: vắng thì chỉ bật khi APP_ENV là môi trường dev.
    API_DOCS_ENABLED: Optional[bool] = None

    # Keycloak JWT Resource Server
    KEYCLOAK_ISSUER: str = "http://localhost:8180/realms/loadmaster"
    KEYCLOAK_AUDIENCE: str = "optimization-service"
    KEYCLOAK_ALLOWED_CLIENT_ID: str = "loadmaster-backend-service"
    KEYCLOAK_REQUIRED_ROLE: str = "OPTIMIZATION_EXECUTE"
    KEYCLOAK_JWKS_URL: Optional[str] = None

    # Keycloak Client Credentials
    # Python lấy access token để gọi Spring Boot
    KEYCLOAK_AUTH_URL: str = "http://localhost:8180"
    KEYCLOAK_REALM: str = "loadmaster"
    KEYCLOAK_CLIENT_ID: str = "optimization-service"
    KEYCLOAK_CLIENT_SECRET: str

    OPTIMIZATION_ENGINE_URL: Optional[str] = None
    OPTIMIZATION_ENGINE_TIMEOUT_SEC: int = 60

    # SA cũ trên bộ dựng EP — chỉ là đường dự phòng của gói PRO / ULTIMATE khi bộ dựng lmai không dùng được
    # (review3_plans.advanced_layouts): ngân sách thời gian (giây, trong giới hạn của request) và số lần giải mã tối đa
    # (mỗi lần giải mã là một lượt EP + DBLF đầy đủ ràng buộc).
    METAHEURISTIC_TIME_BUDGET_SEC: float = 6.0
    METAHEURISTIC_MAX_EVALUATIONS: int = 60
    # Ngân sách được nới tới đủ chừng này lần giải mã khi chuyến lớn (giải mã chậm).
    METAHEURISTIC_MIN_DECODES: int = 5

    # Một hạn chót cho cả job: mọi lượt EP, lần giải mã GA / SA và bước kiểm phương án dùng chung hạn của request
    # (tắt: mỗi lượt EP nhận hạn mới = time_limit_sec, job có thể chạy gần gấp đôi giới hạn).
    # Bật mặc định từ 26/11/2026 (M8, D1 đã duyệt): đo M7 — tắt thì job tới 113 s, 23 % phương án rỗng ở rb_vua.
    OPTIMIZATION_SHARED_DEADLINE_ENABLED: bool = True
    # Xếp nốt (app/service/optimize/fill_remaining.py, 07/12/2026): cách xếp còn kiện bị bỏ vì hết giờ được xếp nốt bằng
    # lượt tham lam nhanh (đủ ràng buộc, kiểm lại cả phương án) — được dùng tới hạn job + min(SEC, RATIO × time_limit_sec)
    # giây (500 kiện / 300 s → 180 s; 90 s → 54 s). 0 = tắt. 6 s / 10 % cũ không đủ cho phần còn lại của chuyến 500 kiện
    # giống nhau (chỉ 136 / 500 trước khi xếp nốt).
    OPTIMIZATION_FILL_GRACE_SEC: float = 180.0
    OPTIMIZATION_FILL_GRACE_RATIO: float = 0.6
    # Kiểm phương án của bộ dựng EP (LoadBalanceSearch) có giới hạn: lần kiểm dỡ hàng tối đa UNLOAD_CHECK_SEC giây
    # (quá thì coi như chưa chứng minh được → không nhận, vẫn fail-closed). Review 3 không còn bước sửa cân bằng.
    LOAD_BALANCE_BOUNDED_ENABLED: bool = True
    LOAD_BALANCE_UNLOAD_CHECK_SEC: float = 3.0
    # Phương án của bộ dựng được kiểm dỡ hàng trong tối đa INITIAL_CHECK_RATIO × thời gian còn lại của lượt
    # (không dưới UNLOAD_CHECK_SEC): đủ cho phương án lớn hợp lệ, mà phương án sai khó chứng minh không ăn hết lượt.
    LOAD_BALANCE_INITIAL_CHECK_RATIO: float = 0.5
    # M8 (26/11/2026, D1): bộ dựng EP dừng sớm hơn hạn chót của lượt một khoảng = max(MIN, RATIO × time_limit_sec)
    # (không quá nửa giới hạn) để còn thời gian kiểm phương án vừa dựng. RATIO = 0 tắt.
    OPTIMIZATION_CHECK_RESERVE_RATIO: float = 0.15
    OPTIMIZATION_CHECK_RESERVE_MIN_SEC: float = 2.0
    # M9 (D1, 26/11/2026): bước EP dựng phương án bằng bộ dựng chung của LoadMaster_AI (app/ml/lmai: state / packer,
    # EP-DBLF, EP-trọng-tâm, 4 bộ trọng số Heuristic-4), kiểm cuối vẫn bằng luật của service. Tắt = bộ dựng EP cũ.
    # Bài có kiện ghim / thiếu numpy / không cách xếp nào qua kiểm → tự lùi về bộ dựng cũ (app/service/optimize/lmai_builder.py).
    # Bật mặc định ở mọi môi trường từ 27/11/2026 (chủ dự án): 420 bài BASIC — hợp lệ 89,3 → 100 %, hàng lên xe +15,7
    # điểm [+13,3; +18,3], job trung bình 50 → 7,7 s. numpy vì thế nằm trong requirements.txt (không cần INSTALL_AI).
    OPTIMIZATION_LMAI_BUILDER_ENABLED: bool = True
    # Gói PRO / ULTIMATE: một chuỗi SA trên bộ dựng lmai (app/service/optimize/lmai_sa.py → review3_plans.run_chain);
    # tắt thì gói PRO chỉ còn bộ dựng như BASIC. Cần bộ dựng M9 đã chạy.
    OPTIMIZATION_LMAI_SA_ENABLED: bool = True
    # Review 3 (KE-HOACH-CODE-LAI-REVIEW3 mục 10 bước 4.5): ba gói chung bộ dựng, khác thời gian tìm kiếm. Trần của MỘT
    # chuỗi mỗi job: PRO một chuỗi SA, ULTIMATE một chuỗi Lumo Ultimate (app/service/optimize/review3_plans.py). Hai mốc
    # chủ dự án chốt 22/12/2026 (Basic 0 / Pro 8 / Ultimate 30 giây; trước đó Ultimate 16 giây). Hạn nhỏ nhất
    # LoadMasterService gửi là 90 giây, nên bộ dựng + 30 giây + lớp 3 (R3_ULTIMATE_SMALLER_SEC) vẫn nằm trong hạn.
    R3_PRO_SEARCH_SEC: float = 8.0
    R3_ULTIMATE_SEARCH_SEC: float = 30.0
    # Trần của cùng phần tìm đó khi vẫn CÒN KIỆN CHƯA XẾP sau phần giờ ở trên (chỉ lõi xếp mới, review3_core.search): tìm tiếp
    # tới khi đủ kiện hoặc tới trần, tính từ lúc bắt đầu tìm. Đã đủ kiện thì không dùng tới. Vẫn nằm trong hạn của job
    # (lmai_target: 67,5 giây khi hạn là 90), nên bước thử xe nhỏ hơn và lưu kết quả không bị lấn. Đặt bằng hai mốc trên để tắt.
    R3_PRO_PATIENCE_SEC: float = 25.0
    R3_ULTIMATE_PATIENCE_SEC: float = 55.0
    # Lõi xếp mới (KE-HOACH-NANG-CAP-XEP-DAY mục 2.3): bật thì gói PRO / ULTIMATE gọi app/ml/lmai/r3_core.py thay chuỗi SA /
    # Lumo Ultimate, cùng hai ngân sách ở trên (app/service/optimize/review3_core.py). Lượt 2 của gợi ý xe cũng
    # dùng lõi mới cho hai gói đó (vehicle_suggestions.py). BASIC (cả lần chạy lẫn gợi ý xe), kiện ghim và phần thử xe nhỏ hơn
    # giữ nguyên. Cần gói numba; thiếu gói, chưa biên dịch xong hay lõi hỏng thì job chạy chuỗi cũ kèm cảnh báo. Mặc định bật (chủ dự án chốt 30/12/2026); đặt PACKING_LOI_MOI=false để về chuỗi cũ: không nạp numba, kết quả như
    # trước. Đổi cờ phải khởi động lại dịch vụ.
    PACKING_LOI_MOI: bool = True
    # Số lượt lõi xếp mới chạy cùng lúc, mỗi lượt một luồng CPU và một hạt giống, trong cùng ngân sách giây; lấy bản tốt nhất.
    # 1: như không có. Các job chạy chồng nhau chia nhau số luồng phụ này. Đừng đặt quá số nhân CPU dành cho dịch vụ tối ưu.
    PACKING_LOI_MOI_SO_LUOT: int = 1
    # Review 3 giai đoạn 5 (gợi ý xe, _fix/r3/gd5/thiet-ke.md G3, G9).
    # Lớp 2: tổng ngân sách xếp thử các loại xe của một lần gợi ý (POST /api/v2/optimization/vehicle-suggestions).
    # Chủ dự án chốt 15 giây (22/12/2026). LoadMasterService chờ `optimization.suggest.timeout-seconds` (30 giây).
    R3_SUGGEST_BUDGET_SEC: float = 15.0
    # Lớp 3: phần thêm sau phần chính của job Ultimate để thử xe nhỏ hơn liền trước (M9 + một chuỗi Lumo Ultimate
    # không kho); giờ còn lại của job ít hơn mốc này thì bỏ qua.
    R3_ULTIMATE_SMALLER_SEC: float = 12.0
    # Planner 3D đợt 9: gửi cách xếp thật kèm tiến độ trong lúc chạy (docs/progress.md, khoá `layout_seq` + `best_layout`).
    # Tắt thì JSON tiến độ như trước. Chỉ bật sau khi LoadMasterService đã có đường
    # GET /api/trips/optimization-jobs/{jobId}/best-layout.
    R3_PROGRESS_LAYOUT_ENABLED: bool = False
    # Mục tiêu thời gian của cả job cho bước tìm kiếm (chuỗi SA / Lumo Ultimate): bước này dừng
    # trước job_start + LMAI_JOB_TARGET_SEC (vẫn trong hạn của request) để còn dư khi máy chủ yếu hơn máy đo
    # (chủ dự án 27/11: 45 s; giả định máy chủ 2–4 nhân tới khi có Q-D6). Không đổi các bước cũ.
    LMAI_JOB_TARGET_SEC: float = 45.0
    # Giá trị này ứng với giới hạn 60 s; job dài hơn (LoadMasterService cho time_limit_sec tăng theo số kiện, 07/12/2026)
    # thì giãn cùng tỉ lệ: 120 s → 90 s, 180 s → 135 s (optimization_client.lmai_target).
    # Lumo Ultimate (LoadMaster_AI Lumo-U; app/service/optimize/lmai_ultimate.py → review3_plans.run_chain): gói ULTIMATE
    # chạy một chuỗi Lumo Ultimate không kho thay cho SA; lỗi thì lùi về SA. Không cần torch.
    OPTIMIZATION_LUMO_ULTIMATE_ENABLED: bool = True
    # Chạy song song các việc độc lập của một job tối ưu (app/service/optimize/parallel_pool.py): các lượt dựng M9 — kết
    # quả giống hệt chạy lần lượt, chỉ ngắn thời gian của job. Số = tối đa bấy nhiêu tiến trình phụ cho cả tiến trình uvicorn (mọi job cộng lại);
    # việc không xin được chỗ ngay thì chạy lần lượt như cũ. 0 = tắt: lần lượt, không tạo tiến trình nào. Đề xuất VPS
    # 5 nhân: 3 (chừa nhân cho LoadMasterService) — chỉ bật sau khi đo trên chính máy đó.
    OPTIMIZATION_PARALLEL_WORKERS: int = 0

    LOADMASTER_SERVICE_URL: str = "http://localhost:8080"
    REDIS_URL: str = "redis://localhost:6379"

    @field_validator("PACKING_REVIEW3")
    @classmethod
    def _review3_only(cls, value: bool) -> bool:
        if not value:
            raise ValueError(
                "PACKING_REVIEW3=false không còn được hỗ trợ: từ Review 3 giai đoạn 7 đường trước Review 3 đã gỡ. "
                "Bỏ biến này hoặc đặt PACKING_REVIEW3=true."
            )
        return value

    model_config = SettingsConfigDict(
        env_file=".env",
        env_file_encoding="utf-8",
        extra="ignore",
    )

    def cors_origins(self) -> list[str]:
        raw = self.CORS_ALLOWED_ORIGINS or self.FRONTEND_URL
        return [origin.strip() for origin in raw.split(",") if origin.strip() and origin.strip() != "*"]

    def api_docs_enabled(self) -> bool:
        if self.API_DOCS_ENABLED is not None:
            return self.API_DOCS_ENABLED
        return self.APP_ENV.strip().lower() in DEV_ENVIRONMENTS


DEV_ENVIRONMENTS = {"development", "dev", "local"}

settings = Settings()
