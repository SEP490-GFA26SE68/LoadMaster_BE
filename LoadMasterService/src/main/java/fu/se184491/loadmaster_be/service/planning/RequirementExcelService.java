package fu.se184491.loadmaster_be.service.planning;

import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementPriority;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.dto.request.planning.RequirementExcelDestinationInput;
import fu.se184491.loadmaster_be.dto.response.planning.DeliveryRequirementResponse;
import fu.se184491.loadmaster_be.dto.response.planning.RequirementExcelPreview;
import fu.se184491.loadmaster_be.entity.Customer;
import fu.se184491.loadmaster_be.entity.account.User;
import fu.se184491.loadmaster_be.entity.company.Company;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirement;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementDestination;
import fu.se184491.loadmaster_be.entity.planning.DeliveryRequirementFile;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.repository.customer.CustomerRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementFileRepository;
import fu.se184491.loadmaster_be.repository.planning.DeliveryRequirementRepository;
import lombok.RequiredArgsConstructor;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
@RequiredArgsConstructor
public class RequirementExcelService {

    /**
     * Mẫu tạo yêu cầu giao (cùng file kho dùng để nhập kiện). Hội đồng bỏ mức dễ vỡ, xếp chồng,
     * tải trên, số tầng, tỷ lệ đỡ đáy, bắt buộc xếp và sức chịu nén mặt trên; Review 3 bỏ thêm độ ưu tiên
     * và nhóm kiện — không còn trên mẫu.
     */
    static final String[] HEADERS = {
            "Mã kiện khách", "Tên kiện", "Dài (cm)", "Rộng (cm)", "Cao (cm)",
            "Khối lượng (kg)", "Số lượng", "Tên điểm giao", "Địa chỉ điểm giao",
            "Hướng đặt", "Giữ thẳng đứng", "Loại hàng", "Mã loại kiện", "Ghi chú"
    };

    /** Mẫu trước Review 3 (thêm "Độ ưu tiên", "Nhóm"): file đã điền vẫn nhận, hai cột đó bị bỏ qua. */
    static final String[] LEGACY_HEADERS = {
            "Mã kiện khách", "Tên kiện", "Dài (cm)", "Rộng (cm)", "Cao (cm)",
            "Khối lượng (kg)", "Số lượng", "Tên điểm giao", "Địa chỉ điểm giao",
            "Hướng đặt", "Giữ thẳng đứng", "Độ ưu tiên", "Nhóm", "Loại hàng", "Mã loại kiện", "Ghi chú"
    };

    static final String TEMPLATE_ERROR =
            "File không đúng mẫu Excel LoadMaster. Tải mẫu, điền mã kiện khách, kích thước (cm), khối lượng (kg), số lượng, điểm giao và thông số xếp còn lại.";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final CustomerRepository customerRepository;
    private final DeliveryRequirementRepository deliveryRequirementRepository;
    private final DeliveryRequirementFileRepository fileRepository;
    private final DeliveryRequirementService deliveryRequirementService;

    public byte[] templateBytes() {
        try (Workbook workbook = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = workbook.createSheet("Yeu cau giao");
            Row header = sheet.createRow(0);
            for (int i = 0; i < HEADERS.length; i++) {
                header.createCell(i).setCellValue(HEADERS[i]);
                sheet.setColumnWidth(i, 22 * 256);
            }
            workbook.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_SERVER_ERROR);
        }
    }

    public RequirementExcelPreview preview(MultipartFile file) {
        List<RequirementExcelPreview.PackageLine> lines = parse(file);
        if (lines.isEmpty()) {
            throw new AppException(ErrorCode.INVALID_INPUT, "File Excel không có dòng kiện hợp lệ");
        }
        Map<String, RequirementExcelPreview.Destination> destinations = new LinkedHashMap<>();
        int expected = 0;
        for (RequirementExcelPreview.PackageLine line : lines) {
            expected += line.quantity();
            String key = line.address().trim().toLowerCase(Locale.ROOT);
            destinations.merge(key, new RequirementExcelPreview.Destination(
                    line.stopName(), line.address(), line.quantity()), (a, b) ->
                    new RequirementExcelPreview.Destination(a.stopName(), a.address(), a.packageCount() + b.packageCount()));
        }
        return new RequirementExcelPreview(expected, List.copyOf(destinations.values()), lines);
    }

    @Transactional
    public DeliveryRequirementResponse create(
            Long companyId,
            Long userId,
            Long customerId,
            LocalDateTime deadline,
            DeliveryRequirementPriority priority,
            String note,
            MultipartFile file,
            String destinationsJson
    ) {
        RequirementExcelPreview parsed = preview(file);
        Customer customer = customerRepository.findById(customerId)
                .orElseThrow(() -> new AppException(ErrorCode.INVALID_INPUT));
        if (customer.getCompany() == null || !companyId.equals(customer.getCompany().getId())) {
            throw new AppException(ErrorCode.INVALID_INPUT);
        }
        List<RequirementExcelDestinationInput> details = parseDestinations(destinationsJson);
        if (!details.isEmpty() && details.size() != parsed.destinations().size()) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Số điểm giao không khớp file Excel");
        }
        RequirementExcelPreview.Destination first = parsed.destinations().get(0);
        DeliveryRequirement requirement = DeliveryRequirement.builder()
                .company(Company.builder().id(companyId).build())
                .customer(customer)
                .destination(first.address())
                .deadline(deadline)
                .priority(priority == null ? DeliveryRequirementPriority.NORMAL : priority)
                .expectedPackageCount(parsed.expectedPackageCount())
                .note(note == null || note.isBlank() ? null : note.trim())
                .status(DeliveryRequirementStatus.PENDING)
                .createdBy(User.builder().id(userId).build())
                .build();
        int seq = 1;
        LocalDateTime earliest = deadline;
        BigDecimal requirementLat = null;
        BigDecimal requirementLng = null;
        for (int i = 0; i < parsed.destinations().size(); i++) {
            RequirementExcelPreview.Destination destination = parsed.destinations().get(i);
            RequirementExcelDestinationInput detail = details.isEmpty() ? null : details.get(i);
            LocalDateTime destDeadline = deadlineAt(detail, deadline);
            if (destDeadline != null && (earliest == null || destDeadline.isBefore(earliest))) {
                earliest = destDeadline;
            }
            BigDecimal latitude = detail == null ? null : detail.latitude();
            BigDecimal longitude = detail == null ? null : detail.longitude();
            if (requirementLat == null && latitude != null && longitude != null) {
                requirementLat = latitude;
                requirementLng = longitude;
            }
            requirement.getDestinations().add(DeliveryRequirementDestination.builder()
                    .requirement(requirement)
                    .sequenceNo(seq++)
                    .stopName(blankToNull(destination.stopName()))
                    .address(destination.address())
                    .latitude(latitude)
                    .longitude(longitude)
                    .deadline(destDeadline)
                    .build());
        }
        requirement.setDeadline(earliest);
        requirement.setDestinationLat(requirementLat);
        requirement.setDestinationLng(requirementLng);
        DeliveryRequirement saved = deliveryRequirementRepository.save(requirement);
        try {
            fileRepository.save(DeliveryRequirementFile.builder()
                    .requirement(saved)
                    .fileName(file.getOriginalFilename() == null ? "yeu-cau-giao.xlsx" : file.getOriginalFilename())
                    .contentType(file.getContentType())
                    .content(file.getBytes())
                    .build());
        } catch (IOException e) {
            throw new AppException(ErrorCode.INTERNAL_SERVER_ERROR);
        }
        return deliveryRequirementService.getById(companyId, saved.getId());
    }

    @Transactional(readOnly = true)
    public ResponseEntity<byte[]> download(Long companyId, Long requirementId) {
        deliveryRequirementRepository.findByIdAndCompanyId(requirementId, companyId)
                .orElseThrow(() -> new AppException(ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND));
        DeliveryRequirementFile stored = fileRepository.findByRequirementId(requirementId)
                .orElseThrow(() -> new AppException(ErrorCode.DELIVERY_REQUIREMENT_NOT_FOUND));
        String name = stored.getFileName() == null ? "yeu-cau-giao.xlsx" : stored.getFileName();
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        stored.getContentType() == null
                                ? "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
                                : stored.getContentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"" + name + "\"")
                .body(stored.getContent());
    }

    private List<RequirementExcelPreview.PackageLine> parse(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Chưa chọn file Excel");
        }
        DataFormatter formatter = new DataFormatter();
        try (Workbook workbook = new XSSFWorkbook(file.getInputStream())) {
            Sheet sheet = workbook.getSheetAt(0);
            if (sheet == null || sheet.getPhysicalNumberOfRows() < 1) {
                throw new AppException(ErrorCode.INVALID_INPUT, TEMPLATE_ERROR);
            }
            validateHeader(formatter, sheet.getRow(0));
            if (sheet.getPhysicalNumberOfRows() < 2) {
                return List.of();
            }
            List<RequirementExcelPreview.PackageLine> lines = new ArrayList<>();
            for (int r = 1; r <= sheet.getLastRowNum(); r++) {
                Row row = sheet.getRow(r);
                if (row == null) {
                    continue;
                }
                String customerCode = cell(formatter, row, 0);
                String address = cell(formatter, row, 8);
                if (customerCode.isBlank() && address.isBlank()) {
                    continue;
                }
                if (customerCode.isBlank() || address.isBlank()) {
                    throw new AppException(ErrorCode.INVALID_INPUT,
                            "Dòng " + (r + 1) + ": cần mã kiện khách và địa chỉ điểm giao");
                }
                int quantity = parseInt(cell(formatter, row, 6), r + 1);
                lines.add(new RequirementExcelPreview.PackageLine(
                        r + 1,
                        customerCode,
                        blankToNull(cell(formatter, row, 1)),
                        parseDecimal(cell(formatter, row, 2), r + 1, "Dài"),
                        parseDecimal(cell(formatter, row, 3), r + 1, "Rộng"),
                        parseDecimal(cell(formatter, row, 4), r + 1, "Cao"),
                        parseDecimal(cell(formatter, row, 5), r + 1, "Khối lượng"),
                        quantity,
                        blankToNull(cell(formatter, row, 7)),
                        address,
                        blankToNull(cell(formatter, row, 9))
                ));
            }
            return lines;
        } catch (IOException e) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Không đọc được file Excel");
        }
    }

    private static void validateHeader(DataFormatter formatter, Row header) {
        if (header == null
                || !matches(formatter, header, HEADERS) && !matches(formatter, header, LEGACY_HEADERS)) {
            throw new AppException(ErrorCode.INVALID_INPUT, TEMPLATE_ERROR);
        }
    }

    private static boolean matches(DataFormatter formatter, Row header, String[] expected) {
        for (int i = 0; i < expected.length; i++) {
            if (!expected[i].equals(cell(formatter, header, i))) {
                return false;
            }
        }
        return true;
    }

    private static String cell(DataFormatter formatter, Row row, int col) {
        Cell cell = row.getCell(col);
        return cell == null ? "" : formatter.formatCellValue(cell).trim();
    }

    private static int parseInt(String raw, int excelRow) {
        if (raw == null || raw.isBlank()) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Dòng " + excelRow + ": thiếu Số lượng");
        }
        try {
            int value = Integer.parseInt(raw.replace(" ", ""));
            if (value < 1) {
                throw new AppException(ErrorCode.INVALID_INPUT, "Dòng " + excelRow + ": số lượng phải ≥ 1");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Dòng " + excelRow + ": số lượng không hợp lệ");
        }
    }

    private static BigDecimal parseDecimal(String raw, int excelRow, String label) {
        if (raw == null || raw.isBlank()) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Dòng " + excelRow + ": thiếu " + label);
        }
        try {
            BigDecimal value = new BigDecimal(raw.replace(',', '.').replace(" ", ""));
            if (value.signum() <= 0) {
                throw new AppException(ErrorCode.INVALID_INPUT, "Dòng " + excelRow + ": " + label + " phải > 0");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Dòng " + excelRow + ": " + label + " không hợp lệ");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    static List<RequirementExcelDestinationInput> parseDestinations(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            RequirementExcelDestinationInput[] rows = JSON.readValue(json, RequirementExcelDestinationInput[].class);
            return rows == null ? List.of() : List.of(rows);
        } catch (Exception e) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Danh sách điểm giao không hợp lệ");
        }
    }

    private static LocalDateTime deadlineAt(RequirementExcelDestinationInput detail, LocalDateTime fallback) {
        if (detail == null) {
            return fallback;
        }
        try {
            LocalDateTime parsed = detail.deadlineAt();
            return parsed == null ? fallback : parsed;
        } catch (DateTimeException e) {
            throw new AppException(ErrorCode.INVALID_INPUT, "Hạn giao điểm đến không hợp lệ");
        }
    }
}
