package fu.se184491.loadmaster_be.service.import_;

import fu.se184491.loadmaster_be.dto.request.PackageImportRow;
import fu.se184491.loadmaster_be.service.import_.Impl.CsvExcelParserServiceImpl;
import fu.se184491.loadmaster_be.service.import_.Impl.PackageImportValidatorServiceImpl;
import fu.se184491.loadmaster_be.repository.cargo.*;
import jakarta.persistence.EntityManager;
import jakarta.persistence.TypedQuery;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackage;
import fu.se184491.loadmaster_be.entity.cargo.CargoPackagePackingProfile;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.order.TransportOrder;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.repository.company.CompanyRepository;
import fu.se184491.loadmaster_be.repository.order.OrderRepository;
import fu.se184491.loadmaster_be.repository.common.AuditLogRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import fu.se184491.loadmaster_be.service.qr.QrCodeService;
import fu.se184491.loadmaster_be.service.import_.Impl.PackageImportServiceImpl;
import org.mockito.ArgumentCaptor;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.mock.web.MockMultipartFile;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class PackageImportParityTest {
    private final CsvExcelParserServiceImpl parser = new CsvExcelParserServiceImpl();
    private final PackageTypeRepository packageTypeRepository = mock(PackageTypeRepository.class);
    private final PackageImportValidatorServiceImpl validator = new PackageImportValidatorServiceImpl(
            mock(CargoPackageRepository.class), packageTypeRepository, mock(EntityManager.class));

    static LinkedHashMap<String, String> fields() {
        var values = new LinkedHashMap<String, String>();
        String[] headers = { "packageCode", "packageName", "length", "width", "height", "weight", "quantity",
                "destination",
                "orientation", "uprightOnly", "fragilityLevel", "stackable", "maxTopLoadKg", "maxLayers",
                "minSupportRatio",
                "priority", "mustLoad", "packingGroup", "note", "handlingClass", "packageTypeCode",
                "topLoadCapacityKgM2" };
        String[] cells = { "SYNTHETIC", "Test", "10", "20", "30", "4.50", "2", "Test", "LWH|WLH", "false", "HIGH",
                "true",
                "0", "2", "0", "0", "false", "group-a", "note", "STANDARD", "", "12.34" };
        for (int i = 0; i < headers.length; i++)
            values.put(headers[i], cells[i]);
        return values;
    }

    static MockMultipartFile file(Map<String, String> values, boolean excel) throws Exception {
        if (!excel) {
            String csv = String.join(",", values.keySet()) + "\n" + values.values().stream()
                    .map(v -> "\"" + v.replace("\"", "\"\"") + "\"").reduce((a, b) -> a + "," + b).orElse("") + "\n";
            return new MockMultipartFile("file", "test.csv", "text/csv", csv.getBytes(StandardCharsets.UTF_8));
        }
        try (var wb = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = wb.createSheet();
            var header = sheet.createRow(0);
            var row = sheet.createRow(1);
            int i = 0;
            for (var entry : values.entrySet()) {
                header.createCell(i).setCellValue(entry.getKey());
                row.createCell(i++).setCellValue(entry.getValue());
            }
            wb.write(out);
            return new MockMultipartFile("file", "test.xlsx", "application/octet-stream", out.toByteArray());
        }
    }

    private BigDecimal sigma(PackageImportRow row) throws Exception {
        // Reflection keeps RED runnable on the old DTO instead of a compilation
        // failure.
        return (BigDecimal) PackageImportRow.class.getMethod("topLoadCapacityKgM2").invoke(row);
    }

    @Test
    void equivalentCsvAndXlsxRetainAllFieldsAndQuantity() throws Exception {
        var csv = parser.parse(file(fields(), false)).getFirst();
        var xlsx = parser.parse(file(fields(), true)).getFirst();
        assertEquals(xlsx, csv);
        assertEquals(2, csv.quantity());
        assertEquals("LWH,WLH", csv.orientation());
        assertEquals(false, csv.uprightOnly());
        assertEquals(true, csv.stackable());
        assertEquals(false, csv.mustLoad());
        assertEquals(3, csv.fragilityLevel());
        assertEquals(0, csv.priority());
        assertEquals(2, csv.maxLayers());
        assertEquals(BigDecimal.ZERO, csv.maxTopLoadKg());
        assertEquals(BigDecimal.ZERO, csv.minSupportRatio());
        assertEquals("group-a", csv.packingGroup());
        assertEquals(new BigDecimal("12.34"), sigma(csv));
        assertFalse(validator.validate(List.of(csv), null).hasErrors());
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void blankRemainsNullAndBasicFilesStayCompatible(boolean excel) throws Exception {
        var values = fields();
        for (String key : List.of("orientation", "uprightOnly", "fragilityLevel", "stackable", "maxTopLoadKg",
                "maxLayers", "minSupportRatio", "priority", "mustLoad", "packingGroup", "topLoadCapacityKgM2"))
            values.put(key, "");
        values.remove("quantity");
        var row = parser.parse(file(values, excel)).getFirst();
        assertEquals(1, row.quantity());
        assertNull(row.uprightOnly());
        assertNull(row.stackable());
        assertNull(row.mustLoad());
        assertNull(row.fragilityLevel());
        assertNull(row.priority());
        assertNull(row.maxTopLoadKg());
        assertNull(sigma(row));
        assertFalse(validator.validate(List.of(row), null).hasErrors());
    }

    @Test
    void legacyBasicCsvHasNoProfileOverrides() throws Exception {
        var row = parser.parse(new MockMultipartFile("file", "old.csv", "text/csv",
                "code,length,width,height,weight,handling_class,address\nOLD,10,20,30,1,STANDARD,Test\n"
                        .getBytes(StandardCharsets.UTF_8)))
                .getFirst();
        assertEquals("OLD", row.packageCode());
        assertEquals(1, row.quantity());
        assertNull(row.stackable());
        assertFalse(validator.validate(List.of(row), null).hasErrors());
    }

    @Test
    void shippedTemplateAppendsSigmaWithoutMovingOldColumns() throws Exception {
        try (var in = getClass().getResourceAsStream("/templates/mau-nhap-kien-chung.xlsx");
                var wb = new XSSFWorkbook(in)) {
            var h = wb.getSheetAt(0).getRow(0);
            assertEquals(16, h.getLastCellNum());
            assertEquals("Mã loại kiện", h.getCell(14).getStringCellValue());
            assertEquals("Ghi chú", h.getCell(15).getStringCellValue());
        }
    }

    @Test
    void legacy21ColumnTemplateStillParses() throws Exception {
        var v = fields();
        v.remove("topLoadCapacityKgM2");
        var row = parser.parse(file(v, true)).getFirst();
        assertNull(sigma(row));
        assertEquals(3, row.fragilityLevel());
        assertEquals(2, row.quantity());
    }

    @ParameterizedTest
    @ValueSource(strings = { "NONE", "LOW", "MEDIUM", "HIGH", "0", "1", "2", "3", "4", "5" })
    void legacyAndNumericLevelsRetained(String value) throws Exception {
        var expected = Map.of("NONE", 0, "LOW", 1, "MEDIUM", 2, "HIGH", 3).getOrDefault(value,
                Character.isDigit(value.charAt(0)) ? Integer.parseInt(value) : 0);
        var v = fields();
        v.put("fragilityLevel", value);
        for (boolean excel : new boolean[] { false, true })
            assertEquals(expected, parser.parse(file(v, excel)).getFirst().fragilityLevel());
    }

    @ParameterizedTest
    @ValueSource(strings = { "0", "50000", "50000.00", "12.30" })
    void sigmaValidBoundaries(String value) throws Exception {
        for (boolean excel : new boolean[] { false, true }) {
            var v = fields();
            v.put("topLoadCapacityKgM2", value);
            var row = parser.parse(file(v, excel)).getFirst();
            assertEquals(0, new BigDecimal(value).compareTo(sigma(row)));
            assertFalse(validator.validate(List.of(row), null).hasErrors());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "50000.01", "9999999999.99" })
    void parserRetainsSigmaBeforeBusinessValidation(String value)
            throws Exception {
        for (boolean excel : new boolean[] { false, true }) {
            var v = fields();
            v.put("topLoadCapacityKgM2", value);

            var row = parser.parse(file(v, excel)).getFirst();

            assertEquals(
                    0,
                    new BigDecimal(value).compareTo(sigma(row)));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "-1", "50000.01", "9999999999.99", "10000000000",
            "0.001", "12.340", "0.000"
    })
    void invalidSigmaReportsExactRowAndField(String value) throws Exception {
        for (boolean excel : new boolean[] { false, true }) {
            var v = fields();
            v.put("topLoadCapacityKgM2", value);
            var row = parser.parse(file(v, excel)).getFirst();
            var result = validator.validate(List.of(row), null);
            assertTrue(result.hasErrors());
            assertTrue(result.errors().stream()
                    .anyMatch(e -> e.rowIndex() == 2 && e.field().equals("topLoadCapacityKgM2")));
            assertEquals(0, result.validCount());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "fragilityLevel", "priority" })
    void invalidLegacyLevelRejected(String field) throws Exception {
        for (boolean excel : new boolean[] { false, true }) {
            var v = fields();
            v.put(field, "2222");
            var r = validator.validate(parser.parse(file(v, excel)), null);
            assertTrue(r.errors().stream().anyMatch(e -> e.rowIndex() == 2 && e.field().equals(field)));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "quantity", "maxLayers", "fragilityLevel", "priority" })
    void fractionalIntegerRejected(String field) throws Exception {
        for (boolean excel : new boolean[] { false, true }) {
            var v = fields();
            v.put(field, "1.5");
            assertThrows(RuntimeException.class, () -> parser.parse(file(v, excel)));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = { "group", "packingGroup", "packing_group", "nhom" })
    void groupAliases(String header) throws Exception {
        var v = fields();
        v.remove("packingGroup");
        v.put(header, "group-b");
        for (boolean excel : new boolean[] { false, true })
            assertEquals("group-b", parser.parse(file(v, excel)).getFirst().packingGroup());
    }

    @ParameterizedTest
    @ValueSource(strings = { "topLoadCapacityKgM2", "top_load_capacity_kg_m2", "sigma" })
    void sigmaAliases(String header) throws Exception {
        var v = fields();
        v.remove("topLoadCapacityKgM2");
        v.put(header, "0");
        for (boolean excel : new boolean[] { false, true })
            assertEquals(BigDecimal.ZERO, sigma(parser.parse(file(v, excel)).getFirst()));
    }

    @Test
    void unknownLegacyExtraColumnDoesNotBreakImport() throws Exception {
        var v = fields();
        v.put("legacyExtra", "ignored");
        assertFalse(validator.validate(parser.parse(file(v, false)), null).hasErrors());
    }

    @ParameterizedTest
    @CsvSource(value = { "false|", "true|", "false|0", "true|0", "false|12.34", "true|12.34" }, delimiter = '|')
    void realParseValidateConfirmPersistsIndependentProfiles(boolean excel, String capacity) throws Exception {
        var packages = mock(CargoPackageRepository.class);
        var types = mock(PackageTypeRepository.class);
        var em = mock(EntityManager.class);
        var companies = mock(CompanyRepository.class);
        var orders = mock(OrderRepository.class);
        var audit = mock(AuditLogRepository.class);
        var requirements = mock(DeliveryRequirementRepository.class);
        var qr = mock(QrCodeService.class);
        @SuppressWarnings("unchecked")
        TypedQuery<Long> query = mock(TypedQuery.class);
        when(em.createQuery(anyString(), eq(Long.class))).thenReturn(query);
        when(query.setParameter(anyString(), any())).thenReturn(query);
        when(query.getSingleResult()).thenReturn(0L);
        var company = Company.builder().id(1L).companyCode("SYNTHETIC").build();
        var requirement = DeliveryRequirement.builder().id(7L).company(company)
                .status(DeliveryRequirementStatus.PENDING)
                .packages(new HashSet<>()).expectedPackageCount(10).build();
        when(requirements.findByIdAndCompanyId(7L, 1L)).thenReturn(Optional.of(requirement));
        when(companies.getReferenceById(1L)).thenReturn(company);
        when(orders.save(any())).thenAnswer(inv -> {
            TransportOrder order = inv.getArgument(0);
            order.setId(100L);
            return order;
        });
        var next = new java.util.concurrent.atomic.AtomicLong(10);
        when(packages.save(any())).thenAnswer(inv -> {
            CargoPackage pkg = inv.getArgument(0);
            pkg.setId(next.getAndIncrement());
            return pkg;
        });
        when(qr.generateQrToken()).thenReturn("synthetic-qr-1", "synthetic-qr-2");
        var service = new PackageImportServiceImpl(parser, new PackageImportValidatorServiceImpl(packages, types, em),
                qr,
                packages, audit, companies, orders, types, em, requirements);
        var type = fu.se184491.loadmaster_be.entity.cargo.PackageType.builder().company(company).typeCode("TYPE")
                .topLoadCapacityKgM2(new BigDecimal("999.99")).build();
        when(types.existsByCompanyIdAndTypeCodeIgnoreCase(1L, "TYPE")).thenReturn(true);
        when(types.findByCompanyIdAndTypeCodeIgnoreCase(1L, "TYPE")).thenReturn(Optional.of(type));
        var values = fields();
        values.put("packageTypeCode", "TYPE");
        values.put("topLoadCapacityKgM2", capacity == null ? "" : capacity);
        var result = service.confirm(file(values, excel), 1L, 99L, 7L);
        assertEquals(2, result.totalImported());
        assertEquals(List.of(10L, 11L), result.packageIds());
        assertEquals(2, result.packages().size());
        assertEquals("SYNTHETIC", result.packages().get(0).customerPackageCode());
        assertNotEquals("SYNTHETIC", result.packages().get(0).packageCode());
        assertTrue(result.packages().get(0).packageCode().startsWith("PKG-"));
        var profile = ArgumentCaptor.forClass(CargoPackagePackingProfile.class);
        verify(em, times(2)).persist(profile.capture());
        assertNotSame(profile.getAllValues().get(0), profile.getAllValues().get(1));
        for (var saved : profile.getAllValues()) {
            assertEquals("LWH,WLH", saved.getOrientation());
            assertEquals(false, saved.getUprightOnly());
            assertEquals(true, saved.getStackable());
            assertEquals(false, saved.getMustLoad());
            assertEquals(3, saved.getFragilityLevel());
            assertEquals(0, saved.getPriority());
            assertEquals(2, saved.getMaxLayers());
            assertEquals(BigDecimal.ZERO, saved.getMaxTopLoadKg());
            assertEquals(BigDecimal.ZERO, saved.getMinSupportRatio());
            assertEquals("group-a", saved.getPackingGroup());
            if (capacity == null)
                assertNull(saved.getTopLoadCapacityKgM2(),
                        "Import must not persist type fallback as a profile override");
            else
                assertEquals(new BigDecimal(capacity), saved.getTopLoadCapacityKgM2());
        }
        assertEquals(2, requirement.getPackages().size());
        verify(audit).save(any());
    }

    @ParameterizedTest
    @ValueSource(strings = { "0,1,2", "LWH,WLH" })
    void numericAndSymbolicOrientationCsvQuoting(String value) throws Exception {
        var v = fields();
        v.put("orientation", value);
        for (boolean excel : new boolean[] { false, true }) {
            var row = parser.parse(file(v, excel)).getFirst();
            assertEquals(value, row.orientation());
            assertFalse(validator.validate(List.of(row), null).hasErrors());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void booleansAndZeroAreNotBlank(boolean value) throws Exception {
        var v = fields();
        for (String field : List.of("uprightOnly", "stackable", "mustLoad"))
            v.put(field, String.valueOf(value));
        v.put("topLoadCapacityKgM2", "0");
        for (boolean excel : new boolean[] { false, true }) {
            var row = parser.parse(file(v, excel)).getFirst();
            assertEquals(value, row.stackable());
            assertEquals(value, row.uprightOnly());
            assertEquals(value, row.mustLoad());
            assertEquals(BigDecimal.ZERO, sigma(row));
        }
    }

    @Test
    void customerCodesMayDuplicateInTheSameFile() throws Exception {
        var first = parser.parse(file(fields(), false)).getFirst();
        var v = fields();
        v.put("packageCode", "SYNTHETIC");
        v.put("quantity", "1");
        var second = parser.parse(file(v, false)).getFirst();
        assertFalse(validator.validate(List.of(first, second), null).hasErrors());
    }

    @Test
    void requirementExcelTemplateParsesForWarehouseImport() throws Exception {
        try (var workbook = new XSSFWorkbook(); var out = new ByteArrayOutputStream()) {
            var sheet = workbook.createSheet();
            var header = sheet.createRow(0);
            String[] headers = {
                    "Mã kiện khách", "Tên kiện", "Dài (cm)", "Rộng (cm)", "Cao (cm)",
                    "Khối lượng (kg)", "Số lượng", "Tên điểm giao", "Địa chỉ điểm giao",
                    "Hướng đặt", "Giữ thẳng đứng", "Độ ưu tiên", "Nhóm", "Loại hàng", "Mã loại kiện", "Ghi chú"
            };
            for (int i = 0; i < headers.length; i++) {
                header.createCell(i).setCellValue(headers[i]);
            }
            var row = sheet.createRow(1);
            String[] cells = {
                    "KH-HCM-004", "Thùng carton giấy ăn", "60", "40", "50", "6.75", "2",
                    "AEON MALL Tân Phú Celadon", "30 Bờ Bao Tân Thắng, phường Sơn Kỳ, quận Tân Phú, TP.HCM",
                    "0,1,2,3,4,5", "Không", "2", "R3B-03", "STANDARD", "TGD-604040", ""
            };
            for (int i = 0; i < cells.length; i++) {
                row.createCell(i).setCellValue(cells[i]);
            }
            workbook.write(out);
            var file = new MockMultipartFile(
                    "file",
                    "yeu-cau-giao.xlsx",
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    out.toByteArray());
            var parsed = parser.parse(file).getFirst();
            assertEquals("KH-HCM-004", parsed.packageCode());
            assertEquals("Thùng carton giấy ăn", parsed.packageName());
            assertEquals(new BigDecimal("60"), parsed.lengthCm());
            assertEquals(new BigDecimal("40"), parsed.widthCm());
            assertEquals(new BigDecimal("50"), parsed.heightCm());
            assertEquals(new BigDecimal("6.75"), parsed.weightKg());
            assertEquals(2, parsed.quantity());
            assertEquals("30 Bờ Bao Tân Thắng, phường Sơn Kỳ, quận Tân Phú, TP.HCM", parsed.destination());
            assertEquals("0,1,2,3,4,5", parsed.orientation());
            assertEquals(false, parsed.uprightOnly());
            assertEquals(2, parsed.priority());
            assertEquals("R3B-03", parsed.packingGroup());
            assertEquals("STANDARD", parsed.handlingClass());
            assertEquals("TGD-604040", parsed.packageTypeCode());
            when(packageTypeRepository.existsByCompanyIdAndTypeCodeIgnoreCase(1L, "TGD-604040")).thenReturn(true);
            assertFalse(validator.validate(List.of(parsed), 1L).hasErrors());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = { false, true })
    void malformedSigmaReportsFieldInsteadOfBeingDropped(boolean excel) throws Exception {
        var v = fields();
        v.put("topLoadCapacityKgM2", "not-a-number");
        var result = validator.validate(parser.parse(file(v, excel)), null);
        assertEquals(0, result.validCount());
        assertTrue(result.errors().stream().anyMatch(e -> e.field().equals("topLoadCapacityKgM2")));
    }
}
