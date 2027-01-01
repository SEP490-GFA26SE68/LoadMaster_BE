# Tiến độ của một lần chạy tối ưu xếp hàng

Trong lúc chạy, `OptimizeService` ghi một đối tượng JSON vào cột `optimization_jobs.progress` (jsonb, V58).
`LoadMasterService` đổi nó thành trường `progress` của `GET /api/trips/optimization-jobs/{jobId}`; web và app đọc ở đó.

| Việc | Ở đâu |
|---|---|
| Bộ báo, nhịp ghi | [`app/service/optimize/job_progress.py`](../app/service/optimize/job_progress.py) |
| Vệt của lần chạy | [`app/service/optimize/progress_trace.py`](../app/service/optimize/progress_trace.py) |
| Số đang chạy của chuỗi tìm kiếm | [`app/service/optimize/search_progress.py`](../app/service/optimize/search_progress.py) |
| Cách xếp thật gửi kèm | [`app/service/optimize/progress_layout.py`](../app/service/optimize/progress_layout.py) |
| Đọc ở máy chủ | `JobProgressJson`, `JobLayoutJson`, `OptimizationJobProgressResponse`, `OptimizationJobLayoutResponse` của `LoadMasterService` |

Ghi tối đa một lần mỗi giây, và chỉ khi có gì đổi. Báo tiến độ không đổi kết quả của lần chạy: bộ báo lỗi hay ghi hỏng
thì lần chạy vẫn đi tiếp, chỉ mất tiến độ.

## Các khoá

```json
{
  "stage": "IMPROVING", "algorithm": "SA", "layouts_tried": 6, "total_packages": 97,
  "best_placed_count": 87, "best_volume_percent": 54.5, "updated_at": "2026-12-23T01:15:02Z",
  "layouts_planned": 6, "best_used_length_cm": 512,
  "search": { "evaluations": 5120, "elapsed_sec": 3.2, "budget_sec": 8, "placed": 90, "volume_percent": 56.1, "used_length_cm": 498.5 },
  "trace": [[1.2, 85, 53.8, 530], [1.6, 87, 54.5, 512], [4.1, 90, 56.1, 498.5]],
  "layout_seq": 1, "best_layout": [[0, 0, 0, 600, 470, 400, 4], [0, 470, 0, 600, 470, 400, 4]]
}
```

Bảy khoá đầu có từ V58 và luôn có mặt (giá trị có thể là `null`). Các khoá sau là tuỳ chọn: **chưa có giá trị thì vắng**,
không ghi `null`, không ghi 0. Nơi đọc gặp khoá vắng thì bỏ dòng tương ứng.

| Khoá JSON | Trường của phản hồi | Nghĩa |
|---|---|---|
| `stage` | `stage` | `BUILDING` dựng các cách xếp đầu · `IMPROVING` chuỗi tìm kiếm · `SELECTING` chọn và chấm ba phương án · `SAVING` kiểm lại và lưu |
| `algorithm` | `algorithm` | thuật toán đang chạy; `null` ở `SELECTING`, `SAVING` |
| `layouts_tried` | `layoutsTried` | số cách xếp đã dựng xong, đếm qua mọi giai đoạn |
| `total_packages` | `totalPackages` | số kiện của bài toán |
| `best_placed_count` | `bestPlacedCount` | số kiện nhiều nhất trong các cách xếp đã xong |
| `best_volume_percent` | `bestVolumePercent` | lấp đầy cao nhất (0–100) trong các cách xếp đã xong |
| `updated_at` | `updatedAt` | lúc ghi (UTC) |
| `layouts_planned` | `layoutsPlanned` | số cách xếp dự định dựng ở `BUILDING` |
| `best_used_length_cm` | `bestUsedLengthCm` | chiều dài thùng đã dùng của cách xếp tốt nhất đã qua kiểm |
| `activity` | `activity` | việc làm thêm trong giai đoạn hiện tại; hiện chỉ có `SMALLER_VEHICLE`: đang thử xếp vừa một xe nhỏ hơn, sau khi đã chọn xong phương án |
| `search` | `search` | số đang chạy của chuỗi tìm kiếm (bảng dưới) |
| `trace` | `trace` | vệt của lần chạy: tối đa 40 điểm `[giây, số kiện, lấp đầy %, chiều dài đã dùng cm]` theo thời gian |
| `layout_seq` | `layoutSeq` | số thứ tự, từ 1, của gói cách xếp đang có; chỉ khi bật công tắc (mục "Cách xếp thật trong lúc chạy") |
| `best_layout` | không có | gói cách xếp; đọc ở đường riêng, phản hồi trạng thái không mang nó |

| Khoá trong `search` | Trường | Nghĩa |
|---|---|---|
| `evaluations` | `evaluations` | số cách xếp chuỗi đã thử |
| `elapsed_sec`, `budget_sec` | `elapsedSec`, `budgetSec` | giây chuỗi đã chạy / được chạy; giây đã chạy có thể nhích quá một chút vì chuỗi làm nốt lượt đang dở |
| `placed`, `volume_percent`, `used_length_cm` | `placed`, `volumePercent`, `usedLengthCm` | ba số của cách tốt nhất chuỗi đang giữ, chưa qua kiểm; chưa có cách nào thì cả ba là `null`, và vắng trong phản hồi |

## Đọc cho đúng

- **Cùng một cách xếp.** `best_placed_count` và `best_volume_percent` là hai số lớn nhất độc lập, có thể thuộc hai cách xếp
  khác nhau. Cần số kiện, lấp đầy và chiều dài của cùng một cách thì đọc `search` khi đang `IMPROVING`, hoặc điểm cuối của
  `trace`.
- **"Tốt hơn"** là nhiều kiện hơn; bằng số kiện thì dùng ít chiều dài hơn. `trace` chỉ thêm điểm khi có cách tốt hơn, nên
  số kiện không giảm — trừ đúng một lần ở `SELECTING`: vệt chốt ở cách tốt nhất đã qua kiểm, có thể kém cách chuỗi vừa giữ.
- **`layouts_tried` không phải tử số của `layouts_planned`.** Giai đoạn sau vẫn đếm tiếp, còn cách trùng hay bị loại thì
  không đếm.
- `search` bắt đầu lại từ đầu ở mỗi chuỗi và giữ số cuối sau khi chuỗi dừng.

## Cách xếp thật trong lúc chạy

Công tắc `R3_PROGRESS_LAYOUT_ENABLED` của `OptimizeService`, **mặc định tắt**. Tắt thì cột và phản hồi không có gì thêm.

Phản hồi trạng thái chỉ mang `layoutSeq`. Số đó đổi thì đọc gói ở `GET /api/trips/optimization-jobs/{jobId}/best-layout`
(cùng vai trò và cùng kiểm công ty với đường trạng thái):

```json
{ "layoutSeq": 1, "boxes": [[0, 0, 0, 600, 470, 400, 4], [0, 470, 0, 600, 470, 400, 4]] }
```

- Mỗi kiện là bảy số nguyên `[x, y, z, dài, rộng, cao, điểm giao]`. Sáu số đầu theo 0,1 cm: x từ vách trước, y từ vách
  phải, z từ sàn; dài, rộng, cao đã theo hướng xoay. Điểm giao là số thứ tự từ 1.
- **Gửi khi có cách tốt hơn**, ở mọi giai đoạn trước `SAVING`; hai gói cách nhau ít nhất 2 giây. Cách tốt hơn tới sớm thì
  đợi; trong lúc đợi có cách tốt hơn nữa thì chỉ gửi cách sau cùng.
- Chỉ gửi cách đã qua kiểm. Trong một chuỗi tìm kiếm thì chưa có cách nào như vậy, nên gói đứng yên tới khi chuỗi dừng, dù
  `search` và `trace` đã báo số cao hơn.
- Quá 600 kiện, hay có một kiện không đổi được (thiếu điểm giao, toạ độ âm), thì bỏ cả gói và giữ gói trước.
- Kiện có ở cả hai gói liền nhau giữ nguyên vị trí trong mảng, để nơi vẽ trượt đúng kiện sang chỗ mới.
- Lần ghi có gói mới: `best_placed_count`, `best_used_length_cm` và, ngoài `IMPROVING`, điểm cuối của `trace` là số của
  chính cách xếp trong gói.
- Bước `SAVING` bỏ hai khoá này. Máy chủ chỉ trả gói khi job đang `RUNNING`; không có gói thì phản hồi 200 không kèm `data`.

Thứ tự triển khai: `LoadMasterService`, rồi `OptimizeService`, rồi web; bật công tắc sau cùng. `LoadMasterService` bản cũ
bỏ qua hai khoá này.

## Khi thêm hay đổi khoá

- Khoá mới là tuỳ chọn và vắng khi chưa có giá trị. `JobProgressJson` bỏ riêng khoá sai dạng, giữ các khoá còn lại; khoá
  lạ thì không đọc.
- **Không thêm tên giai đoạn mới.** Máy chủ gặp `stage` lạ thì bỏ cả tiến độ. Việc mới trong một giai đoạn đi qua
  `activity`, và chỉ sau khi `JobProgressJson` đã biết tên đó.
- Bộ tìm kiếm trong `app/ml/lmai/` không biết gì về tiến độ. Số đi ra qua móc `tick` có sẵn: móc không dùng số ngẫu
  nhiên, và chỉ đọc cách tốt nhất mỗi giây một lần.
