<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset=".github/assets/logo-horizontal-dark.png">
    <img src=".github/assets/logo-horizontal.png" alt="LoadMaster" width="380">
  </picture>
</p>
<p align="center"><b>Plan smarter. Load further.</b></p>
<p align="center">Backend của LoadMaster: API nghiệp vụ cho web và app di động, cùng bộ tối ưu xếp hàng 3D.</p>
<p align="center">
  <a href="https://github.com/SEP490-GFA26SE68/LoadMaster_BE/actions/workflows/ci.yml"><img src="https://github.com/SEP490-GFA26SE68/LoadMaster_BE/actions/workflows/ci.yml/badge.svg?branch=develop" alt="CI"></a>
  <img src="https://img.shields.io/badge/Java-21-006F81?style=flat-square&logo=openjdk&logoColor=white&labelColor=02222D" alt="Java 21">
  <img src="https://img.shields.io/badge/Spring_Boot-4.1-006F81?style=flat-square&logo=springboot&logoColor=white&labelColor=02222D" alt="Spring Boot 4.1">
  <img src="https://img.shields.io/badge/FastAPI-Python_3.12-006F81?style=flat-square&logo=fastapi&logoColor=white&labelColor=02222D" alt="FastAPI, Python 3.12">
  <img src="https://img.shields.io/badge/PostgreSQL-17-006F81?style=flat-square&logo=postgresql&logoColor=white&labelColor=02222D" alt="PostgreSQL">
  <img src="https://img.shields.io/badge/Keycloak-26-006F81?style=flat-square&logo=keycloak&logoColor=white&labelColor=02222D" alt="Keycloak">
</p>
<p align="center">
  <a href="https://loadmastervn.online">Bản chạy thật</a> ·
  <a href="https://github.com/SEP490-GFA26SE68/LoadMaster_FE">Web</a> ·
  <a href="https://github.com/SEP490-GFA26SE68/LoadMaster_BE">Backend</a> ·
  <a href="https://github.com/SEP490-GFA26SE68/LoadMaster_Mobile">Mobile</a>
</p>

## LoadMaster là gì

LoadMaster là hệ thống lập kế hoạch và tối ưu chất xếp hàng 3D cho doanh nghiệp vận tải vừa và nhỏ ở Việt Nam.
Điều phối viên gom yêu cầu giao vào chuyến, tối ưu tuyến, chạy tối ưu xếp hàng rồi duyệt một phương án.
Nhân viên kho soạn hàng và xếp theo đúng phương án đó; tài xế giao từng điểm và đối chiếu từng kiện.
Quản lý công ty theo dõi bảng điều khiển, sự cố và bảng lương. Công ty dùng hệ thống theo gói cước và credit.

## Hệ thống gồm ba repo

| Repo | Dành cho | Công nghệ |
|---|---|---|
| [LoadMaster_FE](https://github.com/SEP490-GFA26SE68/LoadMaster_FE) | Web cho 8 vai trò, trang công khai | React 19 · Vite · Three.js |
| **[LoadMaster_BE](https://github.com/SEP490-GFA26SE68/LoadMaster_BE) (repo này)** | API nghiệp vụ và bộ tối ưu xếp hàng 3D | Spring Boot 4 · FastAPI |
| [LoadMaster_Mobile](https://github.com/SEP490-GFA26SE68/LoadMaster_Mobile) | App tài xế, nhân viên kho, điều phối, quản lý | Expo · React Native |

```mermaid
flowchart LR
    web["Web<br/>LoadMaster_FE"]
    mobile["App di động<br/>LoadMaster_Mobile"]
    lms["LoadMasterService<br/>Spring Boot · Java 21"]
    opt["OptimizeService<br/>FastAPI · Python 3.12"]
    kc["Keycloak<br/>realm loadmaster"]
    pg[("PostgreSQL")]
    redis[("Redis")]
    kafka[["Kafka<br/>tối ưu tuyến chạy nền"]]
    goong["Goong<br/>địa chỉ, chỉ đường"]
    brevo["Brevo<br/>email"]
    vnpay["VNPay<br/>thanh toán"]
    expo["Expo Push<br/>thông báo đẩy"]
    ai["Mô hình AI<br/>của trợ lý Lumo"]

    web -- "đăng nhập" --> kc
    mobile -- "đăng nhập" --> kc
    web -- "REST + token" --> lms
    mobile -- "REST + token" --> lms
    lms -- "job tối ưu xếp hàng" --> opt
    opt -- "trừ, hoàn credit" --> lms
    lms -. "kiểm token, quản lý tài khoản" .-> kc
    opt -. "kiểm token" .-> kc
    lms --> pg
    opt --> pg
    lms --> redis
    lms <--> kafka
    lms --> goong
    lms --> brevo
    lms --> vnpay
    lms --> expo
    lms --> ai

    classDef repo fill:#E7FCFD,stroke:#006F81,stroke-width:2px
    class lms,opt repo
```

Web và app di động chỉ gọi `LoadMasterService`. `OptimizeService` không mở cổng ra ngoài: chỉ `LoadMasterService` gọi nó
bằng token dịch vụ của Keycloak (client credentials), và nó gọi ngược `/api/internal/credits` để trừ hoặc hoàn credit.
Hai dịch vụ dùng chung một cơ sở dữ liệu PostgreSQL.

## Làm được gì

Tám vai trò; mã vai trò là realm role của Keycloak ([`keycloak/import/loadmaster-realm.json`](keycloak/import/loadmaster-realm.json),
enum `UserRole`):

| Vai trò (mã) | Việc chính ở backend |
|---|---|
| Quản trị hệ thống (`SYSTEM_ADMIN`) | Công ty, tài khoản nền tảng, nhật ký, liên hệ của khách, đơn dùng thử, số liệu và phần học của trợ lý |
| Quản lý nền tảng (`SYSTEM_MANAGER`) | Danh mục gói cước, công ty, đơn dùng thử |
| Hỗ trợ khách hàng (`SYSTEM_SUPPORTER`) | Yêu cầu hỗ trợ của mọi công ty, liên hệ của khách |
| Quản trị công ty (`ADMIN`) | Người dùng, nhật ký, thông tin công ty, gói cước, nạp credit, hoá đơn, thoả thuận dịch vụ |
| Quản lý công ty (`MANAGER`) | Bảng điều khiển, kho bãi, bảng lương tài xế, điều phối, kho; sự cố được chuyển lên |
| Điều phối viên (`DISPATCHER`) | Yêu cầu giao, chuyến, tối ưu tuyến, tối ưu và duyệt phương án xếp hàng, giám sát, duyệt xác nhận tay |
| Nhân viên kho (`WAREHOUSE_WORKER`) | Kho kiện, loại kiện, nhập file kiện, nhãn QR, soạn hàng, xếp hàng theo phương án |
| Tài xế (`DRIVER`) | Chuyến của mình, xuất phát, đến điểm, dỡ và đối chiếu kiện, sự cố, GPS, bằng chứng giao hàng |

Theo nhóm chức năng (68 controller trong `LoadMasterService`):

| Nhóm | Có gì |
|---|---|
| Tối ưu xếp hàng 3D | Một lần chạy ra một tới ba phương án khác nhau: gọn nhất, gom theo điểm giao, vững nhất (trùng cách xếp thì bỏ bớt), mỗi phương án kèm bộ chỉ số để so. Phương án còn kiện chưa xếp không duyệt được. Hạng thuật toán theo gói: `BASIC` chạy EP-DBLF, `PRO` thêm SA, `ULTIMATE` thêm mô hình Lumo (cần torch, thiếu thì chạy heuristic). Giới hạn thời gian theo số kiện. Kiểm sức chở trước khi chạy, ghim kiện, chạy lại, chỉnh tay rồi duyệt bản chỉnh |
| Tối ưu tuyến | Thứ tự điểm và giờ đến dự kiến qua Goong, chạy nền bằng job (`route_optimization_jobs`); Goong lỗi thì thử lại sau 15 giây, 45 giây, 2 phút…, dừng sau 10 lần hoặc 15 phút |
| Kho và giao hàng | Soạn hàng, báo thiếu, xếp theo phương án đã duyệt, kiện hỏng, xác nhận tay chờ điều phối duyệt; tài xế xin nhận chuyến, dỡ bằng QR hoặc mã, bằng chứng giao hàng (ảnh, chữ ký) |
| Giám sát | Vị trí xe, giờ đến tính từ vị trí, nguy cơ trễ hạn, sự cố trên đường, chuyển quản lý, gia hạn, tuyến thay thế, đổi thứ tự điểm khi xe đang chạy |
| Dữ liệu vận hành | Xe, loại xe (kiểu thân, giới hạn trục), xe có mặt tại kho, điều chuyển xe, kho kiện, loại kiện, yêu cầu giao, khách hàng |
| Gói cước và credit | Ba hạng gói, sổ cái credit, một lần tối ưu 2 credit, chạy lại 1 credit, cảnh báo sắp hết credit; thanh toán VNPay (có chế độ giả lập), hoá đơn |
| Bảng lương | Tài xế, điều phối, kho: đơn giá theo kỳ, tính và chốt tháng, phiếu lương của từng người |
| Tài khoản | Đăng ký dùng thử và tự đăng ký có OTP qua email, đặt lại mật khẩu, mật khẩu tạm, thông báo trong app và thông báo đẩy |
| Trợ lý AI Lumo | Hỏi đáp trên trang công khai và trong ứng dụng, thẻ đề xuất (đưa yêu cầu vào chuyến, duyệt, chạy tối ưu), tóm tắt hôm nay, đọc tin nhắn của khách thành bản nháp yêu cầu giao, màn học cho đội hỗ trợ. Tắt mặc định |

## Kiến trúc của repo này

```
LoadMasterService/          Spring Boot 4.1, Java 21, Maven
  src/main/java/.../        controller · service · repository · entity · client (Goong, Brevo, VNPay, Expo, Keycloak)
  src/main/resources/       application.yml, db/migration (V*.sql), db/manual, nội dung trợ lý
  docker-compose.yml        Postgres, Keycloak, Redis, Kafka cho máy dev
OptimizeService/            FastAPI, Python 3.12
  app/service/optimize/     bộ xếp, so phương án, chạy song song, nhặt lại job còn chờ
  app/ml/                   mô hình Lumo (gói ULTIMATE)
keycloak/                   realm loadmaster để import, script đặt origin web
docker-compose.prod.yml     LoadMasterService, OptimizeService, Redis, Kafka cho production
```

Một lần tối ưu xếp hàng: `POST /api/trips/{tripId}/optimize-loading` → `LoadMasterService` giữ credit, ghi job và gửi sang
`OptimizeService` → `OptimizeService` trả 202, chạy nền, ghi các phương án vào PostgreSQL → web và app đọc tiến độ qua
`GET /api/trips/optimization-jobs/{jobId}` (các khoá: [`progress.md`](OptimizeService/docs/progress.md)). Job còn chờ mà
chưa được lên lịch chạy thì `OptimizeService` tự nhặt lại.

Tối ưu tuyến đi qua outbox trong PostgreSQL: `KAFKA_ENABLED=true` thì đẩy lên topic `route.optimize.requested`, `false` thì
worker nội bộ đọc thẳng outbox (CI và test chạy cách này).

## Chạy trên máy

Yêu cầu: JDK 21, Python 3.12, Docker.

```bash
# 1. Cấu hình (không commit file .env)
cp LoadMasterService/.env.example LoadMasterService/.env
cp OptimizeService/.env.example OptimizeService/.env

# 2. Postgres 17, Keycloak 26 (cổng 8180, tự import realm), Redis, Kafka
docker compose -f LoadMasterService/docker-compose.yml up -d

# 3. LoadMasterService (cổng 8080)
cd LoadMasterService && ./mvnw spring-boot:run

# 4. OptimizeService (cổng 8000), ở terminal khác
cd OptimizeService
python -m venv .venv && source .venv/bin/activate   # Windows: .venv\Scripts\activate
pip install -r requirements.txt
pip install -r requirements-ai.txt                  # tuỳ chọn: mô hình Lumo của gói ULTIMATE (torch CPU, vài GB)
uvicorn app.main:app --port 8000 --reload
```

- `LoadMasterService` tự đọc `.env` ở gốc repo hoặc `LoadMasterService/.env` (chạy bằng IntelliJ cũng được).
- `SPRING_PROFILES_ACTIVE=dev` tạo admin, công ty, dữ liệu mẫu, bật thanh toán giả lập và Swagger UI (`/swagger-ui.html`).
  Chỉ đặt trên DB của riêng mình; không đặt khi trỏ vào DB dùng chung.
- Schema chạy ở `ddl-auto=validate` và Flyway tắt. Repo không có script dựng schema gốc: các `V*.sql` nối tiếp từ baseline 41.
  DB của riêng mình thì dựng từ bản sao lưu của DB chung, rồi chạy các `V*.sql` còn thiếu.
- Web chạy ở `http://localhost:5173` (giá trị mặc định của `FRONTEND_URL` và CORS).

## Cấu hình

Mẫu đầy đủ: [`LoadMasterService/.env.example`](LoadMasterService/.env.example),
[`OptimizeService/.env.example`](OptimizeService/.env.example), [`.env.prod.example`](.env.prod.example).

| Biến | Nghĩa | Mặc định |
|---|---|---|
| `DATABASE_URL`, `POSTGRES_USER`, `POSTGRES_PASSWORD` | PostgreSQL dạng JDBC, hai dịch vụ cùng đọc | bắt buộc |
| `KEYCLOAK_AUTH_URL` | Keycloak để kiểm token, phải trùng Keycloak mà web và mobile đăng nhập | bắt buộc |
| `LOADMASTER_BACKEND_CLIENT_SECRET`, `KEYCLOAK_USER_ADMIN_CLIENT_SECRET` | Hai client dịch vụ của realm | bắt buộc |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | Mã OTP, đặt lại mật khẩu, bộ đếm của trợ lý | `localhost:6379` |
| `KAFKA_ENABLED`, `KAFKA_BOOTSTRAP_SERVERS` | Tối ưu tuyến qua Kafka hay worker nội bộ | `false` |
| `GOONG_API_KEY` | Tìm địa chỉ, chỉ đường, ma trận khoảng cách | rỗng |
| `BREVO_API_KEY`, `BREVO_SENDER_EMAIL`, `OTP_HMAC_SECRET` | Gửi email và ký mã OTP | bắt buộc |
| `VNPAY_MOCK`, `VNPAY_TMN_CODE`, `VNPAY_HASH_SECRET` | Thanh toán; `VNPAY_MOCK=true` mở `/api/payment/mock-checkout` | `false` |
| `PUSH_ENABLED`, `EXPO_ACCESS_TOKEN` | Thông báo đẩy qua Expo | `false` |
| `ASSISTANT_ENABLED` | Bật trợ lý AI Lumo (kèm khoá của mô hình, xem khối `assistant` trong `application.yml`) | `false` |
| `OPTIMIZATION_TIME_LIMIT_TIERS` | Giới hạn thời gian tối ưu theo số kiện, "tối đa số kiện=giây" | `150=90,300=180,600=300` |
| `OPTIMIZATION_TIME_LIMIT_ABOVE_MAX_SECONDS` | Giới hạn khi nhiều kiện hơn bậc cuối | `300` |
| `OPTIMIZATION_PARALLEL_WORKERS` | Số tiến trình phụ của `OptimizeService` chạy song song các chuỗi tìm kiếm; `0` là chạy lần lượt | `0` |
| `FRONTEND_URL`, `CORS_ALLOWED_ORIGINS` | Origin web được gọi API | `http://localhost:5173` |
| `API_DOCS_ENABLED` | Swagger UI và `/v3/api-docs` | `false` (dev: `true`) |
| `QR_AES_SECRET` | Khoá mã hoá mã QR của kiện | bắt buộc |

<details>
<summary>Biến riêng của OptimizeService</summary>

| Biến | Nghĩa | Mặc định |
|---|---|---|
| `KEYCLOAK_ISSUER`, `KEYCLOAK_AUDIENCE`, `KEYCLOAK_ALLOWED_CLIENT_ID`, `KEYCLOAK_REQUIRED_ROLE` | Chỉ nhận token của `loadmaster-backend-service` có quyền `OPTIMIZATION_EXECUTE` | realm `loadmaster` ở `localhost:8180` |
| `KEYCLOAK_CLIENT_ID`, `KEYCLOAK_CLIENT_SECRET` | Token để gọi ngược `LoadMasterService` | `optimization-service`, bắt buộc |
| `LOADMASTER_SERVICE_URL` | Địa chỉ `LoadMasterService` | `http://localhost:8080` |
| `LUMO_MODEL_PATH`, `LUMO_MODELS_DIR`, `LUMO_TIME_BUDGET_SEC` | Mô hình Lumo của gói `ULTIMATE` | `app/ml/models/…`, `8.0` |
| `METAHEURISTIC_TIME_BUDGET_SEC`, `METAHEURISTIC_MAX_EVALUATIONS` | Ngân sách của bước SA | `6.0`, `60` |
| `PACKING_REVIEW3` | Luật xếp hàng Review 3; `false` không còn được hỗ trợ (dịch vụ không khởi động) | `true` |
| `R3_PROGRESS_LAYOUT_ENABLED` | Gửi cách xếp đang có kèm tiến độ ([`progress.md`](OptimizeService/docs/progress.md)); bật sau khi `LoadMasterService` cùng bản đã chạy | `false` |
| `WEB_CONCURRENCY` | Số worker uvicorn | `1` |

</details>

## Kiểm thử

```bash
# LoadMasterService: H2 với src/test/resources/config/application.yml; test migration dùng Testcontainers (cần Docker)
cd LoadMasterService && ./mvnw test

# OptimizeService: SQLite, token RS256 tự ký như Keycloak; chạy từ thư mục OptimizeService
cd OptimizeService
DATABASE_URL=sqlite:///./pytest-ci.db KEYCLOAK_CLIENT_SECRET=ci-dummy python -m pytest -q -m "not integration"
```

Số liệu lần CI gần nhất trên `develop` (run [48021410102](https://github.com/SEP490-GFA26SE68/LoadMaster_BE/actions/runs/48021410102),
08/12/2026, commit `abcceb54`):

| Dịch vụ | Kết quả |
|---|---|
| LoadMasterService (`mvn test`) | 4.014 test, 0 lỗi, 15 bỏ qua |
| OptimizeService (`pytest -m "not integration"`) | 2.008 đạt, 37 bỏ qua, 17 không chọn (mark `integration`) |

Workflow [`ci.yml`](.github/workflows/ci.yml) chạy cho `main`, `develop`, `feat/**`, `fix/**`, `feature/**`, `hotfix/**`
và mọi pull request vào `main`, `develop`; ở pull request còn build thử hai Docker image và kiểm `docker-compose.prod.yml`.
Workflow [`assistant-eval.yml`](.github/workflows/assistant-eval.yml) chấm trợ lý Lumo với mô hình thật: chạy tay, hoặc gắn
nhãn `lumo-eval` vào pull request vào `develop`.

## Triển khai

Đẩy lên `main` thì [`cd.yml`](.github/workflows/cd.yml) chạy: SSH vào máy chủ production (địa chỉ và khoá nằm trong secret
của repo), kéo `main`, build lại `optimize-service` rồi `loadmaster-service` bằng Docker Compose, khởi động lại hai container
và reload nginx của web. Chạy tay được và chọn một dịch vụ. Compose và file `.env` của production nằm trên máy chủ, ngoài repo.

[`docker-compose.prod.yml`](docker-compose.prod.yml) là mẫu chạy trên một máy: `LoadMasterService`, `OptimizeService`,
Redis, Kafka; PostgreSQL và Keycloak ở ngoài. Chỉ `LoadMasterService` mở cổng (mặc định `127.0.0.1:8080` cho reverse proxy).

```bash
cp .env.prod.example .env.prod      # điền giá trị thật
docker compose --env-file .env.prod -f docker-compose.prod.yml up -d --build
curl -fsS http://127.0.0.1:8080/actuator/health
```

**Migration chạy tay, trước khi đưa lên `main`.** Flyway tắt (`spring.flyway.enabled: false`) và Hibernate chạy
`ddl-auto: validate`: bảng hay cột mà entity cần nhưng DB chưa có thì `LoadMasterService` không khởi động. Mỗi file
`db/migration/V*.sql` mới phải chạy trên DB production trước khi gộp vào `main`:

1. Sao lưu DB.
2. Chạy các file `V*.sql` mới theo thứ tự số (các file viết để chạy lại an toàn).
3. Gộp vào `main` để CD deploy.

**Sửa dữ liệu bằng tay** ở [`LoadMasterService/src/main/resources/db/manual/`](LoadMasterService/src/main/resources/db/manual)
(Flyway không đọc thư mục này). Mỗi việc một cặp file: chạy file `-preview.sql` (chỉ đọc), xem kết quả, sao lưu DB, rồi mới
chạy file sửa.

**Keycloak cho tên miền thật.** Đặt `LOADMASTER_WEB_URL` (origin web, `https`, không `/` cuối) trước lần import realm đầu
tiên. Realm đã có thì chạy [`keycloak/scripts/set-web-url.sh`](keycloak/scripts/set-web-url.sh) trong container Keycloak.
`FRONTEND_URL` và `CORS_ALLOWED_ORIGINS` phải trùng origin đó.

## Làm việc trên repo

| Nhánh | Dùng làm gì |
|---|---|
| `main` | Bản đang chạy production; mỗi lần đẩy là một lần deploy |
| `develop` | Nhánh phát triển, vào bằng pull request |
| `feat/**`, `fix/**` | Một việc một nhánh, gộp về `develop` |

- Commit theo Conventional Commits: `feat(optimize): …`, `fix(db): …`, `test(route): …`.
- Đổi schema: thêm `V<số>__<tên>.sql` chạy lại an toàn kèm test migration (`src/test/java/.../migration`), và ghi trong pull
  request rằng phải chạy tay trước khi lên `main`.
- Không commit `.env`, `.env.prod` hay khoá của dịch vụ ngoài.

<p align="center"><sub>LoadMaster · SEP490 · GFA26SE68</sub></p>
