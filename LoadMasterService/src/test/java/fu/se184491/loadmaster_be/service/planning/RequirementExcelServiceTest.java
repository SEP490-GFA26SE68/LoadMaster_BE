package fu.se184491.loadmaster_be.service.planning;

import fu.se184491.loadmaster_be.dto.response.planning.RequirementExcelPreview;
import fu.se184491.loadmaster_be.exception.AppException;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.io.ByteArrayOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RequirementExcelServiceTest {

    private final RequirementExcelService service = new RequirementExcelService(null, null, null, null);

    @Test
    void previewGroupsStopsAndSumsQuantities() throws Exception {
        RequirementExcelPreview preview = service.preview(excel(
                line("KH-1", "Thung A", "40", "30", "20", "5", "2", "Kho A", "1 Nguyen Trai"),
                line("KH-1", "Thung B", "40", "30", "20", "5", "1", "Kho B", "2 Le Loi", "0,1,2", "Không", "STANDARD", "TGD-604040", "gap")
        ));
        assertEquals(3, preview.expectedPackageCount());
        assertEquals(2, preview.destinations().size());
        assertEquals("1 Nguyen Trai", preview.destinations().get(0).address());
        assertEquals(2, preview.destinations().get(0).packageCount());
        assertEquals("KH-1", preview.packages().get(0).customerPackageCode());
    }

    @Test
    void parseDestinationsReadsLatLngAndDeadline() {
        var rows = RequirementExcelService.parseDestinations(
                "[{\"latitude\":16.05,\"longitude\":108.22,\"deadline\":\"2099-12-31T17:00:00\"}]");
        assertEquals(1, rows.size());
        assertEquals("16.05", rows.get(0).latitude().toPlainString());
        assertEquals(java.time.LocalDateTime.of(2099, 12, 31, 17, 0), rows.get(0).deadlineAt());
    }

    @Test
    void previewRejectsWrongHeaders() throws Exception {
        AppException error = assertThrows(AppException.class, () -> service.preview(excelWithHeaders(
                new String[]{"Mã", "Tên", "Dài", "Rộng", "Cao", "Kg", "SL", "Điểm", "Địa chỉ", "Ghi chú"},
                line("KH-1", "Thung", "40", "30", "20", "5", "1", "Kho A", "1 Nguyen Trai")
        )));
        assertEquals(RequirementExcelService.TEMPLATE_ERROR, error.getMessage());
    }

    @Test
    void previewRejectsMissingPackageSpecs() throws Exception {
        AppException error = assertThrows(AppException.class, () -> service.preview(excel(
                line("KH-1", "Thung", "", "30", "20", "5", "1", "Kho A", "1 Nguyen Trai")
        )));
        assertEquals("Dòng 2: thiếu Dài", error.getMessage());
    }

    @Test
    void previewRejectsBlankQuantity() throws Exception {
        AppException error = assertThrows(AppException.class, () -> service.preview(excel(
                line("KH-1", "Thung", "40", "30", "20", "5", "", "Kho A", "1 Nguyen Trai")
        )));
        assertEquals("Dòng 2: thiếu Số lượng", error.getMessage());
    }

    @Test
    void previewRejectsBlankCustomerCode() throws Exception {
        assertThrows(AppException.class, () -> service.preview(excel(
                line("", "Thung", "40", "30", "20", "5", "1", "Kho A", "1 Nguyen Trai")
        )));
    }

    @Test
    void templateBytesUsesCommitteeHeaders() {
        byte[] bytes = service.templateBytes();
        assertEquals(14, RequirementExcelService.HEADERS.length);
        assertEquals("Hướng đặt", RequirementExcelService.HEADERS[9]);
        assertEquals("Ghi chú", RequirementExcelService.HEADERS[13]);
        assertTrue(bytes.length > 0);
        String joined = String.join("|", RequirementExcelService.HEADERS);
        assertFalse(joined.contains("Mức dễ vỡ"));
        assertFalse(joined.contains("Cho xếp chồng"));
        assertFalse(joined.contains("Bắt buộc xếp"));
        assertFalse(joined.contains("Sức chịu nén"));
        assertFalse(joined.contains("Độ ưu tiên"));
        assertFalse(joined.contains("Nhóm"));
    }

    /** Review 3 bỏ "Độ ưu tiên", "Nhóm" khỏi mẫu; file điền theo mẫu 16 cột cũ vẫn nhận. */
    @Test
    void previewStillAcceptsTheSixteenColumnTemplate() throws Exception {
        RequirementExcelPreview preview = service.preview(excelWithHeaders(
                new String[]{
                        "Mã kiện khách", "Tên kiện", "Dài (cm)", "Rộng (cm)", "Cao (cm)", "Khối lượng (kg)",
                        "Số lượng", "Tên điểm giao", "Địa chỉ điểm giao", "Hướng đặt", "Giữ thẳng đứng",
                        "Độ ưu tiên", "Nhóm", "Loại hàng", "Mã loại kiện", "Ghi chú"},
                new String[]{
                        "KH-1", "Thung B", "40", "30", "20", "5", "3", "Kho B", "2 Le Loi", "0,1,2", "Không",
                        "2", "R3B-03", "STANDARD", "TGD-604040", "gap"}));
        assertEquals(3, preview.expectedPackageCount());
        assertEquals("2 Le Loi", preview.destinations().get(0).address());
    }

    private static String[] line(
            String code, String name, String length, String width, String height, String weight, String qty,
            String stop, String address
    ) {
        return line(code, name, length, width, height, weight, qty, stop, address, "", "", "", "", "");
    }

    private static String[] line(
            String code, String name, String length, String width, String height, String weight, String qty,
            String stop, String address, String orientation, String upright,
            String handling, String type, String note
    ) {
        return new String[]{
                code, name, length, width, height, weight, qty, stop, address,
                orientation, upright, handling, type, note
        };
    }

    private static MockMultipartFile excel(String[]... rows) throws Exception {
        return excelWithHeaders(RequirementExcelService.HEADERS, rows);
    }

    private static MockMultipartFile excelWithHeaders(String[] headers, String[]... rows) throws Exception {
        try (var workbook = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet();
            var header = sheet.createRow(0);
            for (int i = 0; i < headers.length; i++) {
                header.createCell(i).setCellValue(headers[i]);
            }
            int r = 1;
            for (String[] row : rows) {
                var excelRow = sheet.createRow(r++);
                for (int c = 0; c < row.length; c++) {
                    excelRow.createCell(c).setCellValue(row[c]);
                }
            }
            workbook.write(out);
            return new MockMultipartFile("file", "yeu-cau.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", out.toByteArray());
        }
    }
}
