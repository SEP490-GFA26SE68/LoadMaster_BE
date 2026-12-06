# Báo cáo unit test v1.1 (Report 5, mục 5.2)

Bản v1.1 của phần **5.2 Unit Testing Summary Report** trong Report 5 (LoadMaster_SRS). Thư mục này giữ số liệu,
kết quả chạy gốc và script tính số, để ai cũng đối chiếu hoặc chạy lại được.

| | |
|---|---|
| Ngày chạy | 05/12/2026, chạy đủ cả bốn bộ test, lần lượt từng bộ |
| Kết quả | 11.651 unit test, **0 lỗi** |
| Bản trước | v1.0, 01/12/2026: 10.785 test, 864 test gán vào 48 chức năng |
| Bản này | 11.651 test; bảng 80 có 62 dòng, 1.593 test (N 840 · A 401 · B 352) |

## Đã chạy trên commit nào

| Repo | Nhánh | Commit | CI trên GitHub ở đúng commit đó |
|---|---|---|---|
| LoadMaster_BE (backend + OptimizeService) | `develop` | `1d324d43` | [push](https://github.com/SEP490-GFA26SE68/LoadMaster_BE/actions/runs/47354251844) · [pull request](https://github.com/SEP490-GFA26SE68/LoadMaster_BE/actions/runs/47354408492) |
| LoadMaster_FE | `developer` | `04bd9f7e` | [push](https://github.com/SEP490-GFA26SE68/LoadMaster_FE/actions/runs/47388691877) · [pull request](https://github.com/SEP490-GFA26SE68/LoadMaster_FE/actions/runs/47392688447) |
| LoadMaster_Mobile | `developer` | `4e973cc` | [push](https://github.com/SEP490-GFA26SE68/LoadMaster_Mobile/actions/runs/47181855486) · [pull request](https://github.com/SEP490-GFA26SE68/LoadMaster_Mobile/actions/runs/47342380524) |

Các lượt CI ở trên chạy cùng bộ test trên máy của GitHub và đều xanh. Đó là bằng chứng không sửa tay được.

## Trong thư mục này

| File | Là gì |
|---|---|
| `Report5_UnitTest_v1.1.docx` | Bản Word của mục 5.2 (bảng 79, bảng 80, chỉ số tổng, nhật ký thay đổi) để chép vào Report 5 |
| `table-79.csv` | Bảng 79: số test theo từng phần hệ thống |
| `table-80.csv` | Bảng 80: số test theo chức năng (cột `Version` ghi dòng nào có từ v1.0, dòng nào mới ở v1.1) |
| `evidence/be-surefire-reports.zip` | Kết quả Maven Surefire của backend: 307 file XML, 3.100 test (3.090 qua, 10 bỏ qua, 0 lỗi) |
| `evidence/py-junit.xml` | Kết quả pytest của OptimizeService: 1.195 test (1.165 qua, 30 bỏ qua, 0 lỗi) |
| `evidence/fe-vitest.json` | Kết quả Vitest của web: 636 file, 5.556 test qua |
| `evidence/mobile-jest.json` | Kết quả Jest của mobile: 241 suite, 1.840 test qua |
| `evidence/new-tests-by-function.csv` | Danh sách 729 test mới (sau 01/12) của các dòng mới ở bảng 80, kèm file test và trạng thái |
| `scripts/` | Script tính số và dựng file Word (mục cuối) |

Kết quả chạy đã được làm sạch: bỏ đường dẫn trên máy chạy, tên máy và thuộc tính hệ thống của JVM. Số test giữ nguyên.

## Lệnh đã chạy

```bash
# Backend (LoadMaster_BE/LoadMasterService), bỏ test cần Docker / Testcontainers
./mvnw -B test '-Dtest=!*PostgresTest,!*IntegrationTest,!UserTimestampMigrationAuditTest' -Dsurefire.failIfNoSpecifiedTests=false

# OptimizeService (LoadMaster_BE/OptimizeService), biến môi trường giống CI
DATABASE_URL=sqlite:///./pytest-ci.db KEYCLOAK_CLIENT_SECRET=ci-dummy python -m pytest -q -m "not integration" --junitxml=py-junit.xml

# Web (LoadMaster_FE)
pnpm exec vitest run --maxWorkers=6 --reporter=json --outputFile=fe-vitest.json

# Mobile (LoadMaster_Mobile)
pnpm exec jest --ci --json --outputFile=mobile-jest.json
```

Không tính vào bảng 79 (giống v1.0, vì không phải unit test):
- Test backend cần Docker / Testcontainers (`*PostgresTest`, `*IntegrationTest`, `UserTimestampMigrationAuditTest`).
- Bài chấm trợ lý AI gọi mô hình thật (`AssistantEvalTest`, `KnowledgeDraftEvalTest`): 10 test, tự bỏ qua khi không có `ASSISTANT_EVAL`.
- Test OptimizeService đánh dấu `integration` (17 test không chạy) và test PostgreSQL tuỳ chọn (30 test bỏ qua khi không có CSDL).

pytest ở máy chạy bằng Python 3.14. Dockerfile và CI dùng Python 3.12, CI cũng xanh trên cùng commit.

## Cách tính các dòng mới của bảng 80

- Dòng 1–48 giữ nguyên số của v1.0. Chỉ cột Use case được đổi theo cách đánh số cuối cùng của SRS (UC-1 … UC-115).
- Dòng 49–62 là chức năng làm mới hoặc mở rộng sau 01/12/2026. Mỗi dòng chỉ tính **test thêm từ sau mốc đó**:
  - file test mới: tính mọi test trong file;
  - file test có từ trước: chỉ tính test có tên nằm trên dòng thêm mới (`it`/`test`/`def test_`/`@Test`) của `git diff` so với commit cuối ngày 01/12/2026.

  Danh sách cụ thể nằm ở `evidence/new-tests-by-function.csv`. Mọi test trong đó đều qua ở lần chạy 05/12.
- N (bình thường), A (bất thường: dữ liệu sai, bị từ chối, lỗi) và B (biên: giới hạn, thiếu dữ liệu tuỳ chọn, cỡ cực trị) được xếp theo tên và nội dung từng test.
- Dòng `VanTruck3DModel` có 427 test vì cùng một phép kiểm hình học chạy lại cho mỗi kiểu thân xe và mỗi cỡ thùng.

## Chạy lại script

Cần Node 20 trở lên. Trong thư mục `scripts/`:

```bash
node build-tables.cjs            # ghi lại table-79.csv, table-80.csv, evidence/new-tests-by-function.csv
npm i --no-save docx@9 && node build-docx.cjs   # dựng lại Report5_UnitTest_v1.1.docx
```

Số của hai bảng nằm ở `report-data.cjs`. `build-docx.cjs` tự dừng nếu tổng N + A + B của một dòng hay của cả bảng lệch.

`rows.cjs` gom test mới theo từng dòng (`rows-map.json` → `rows-tests.json`). Script này cần ba bản checkout
`be`, `fe`, `mobile` (đủ lịch sử git) và kết quả chạy chưa nén, đặt trong thư mục `UT_DIR`:

```bash
UT_DIR=/duong/dan/thu-muc-chay node rows.cjs
```
