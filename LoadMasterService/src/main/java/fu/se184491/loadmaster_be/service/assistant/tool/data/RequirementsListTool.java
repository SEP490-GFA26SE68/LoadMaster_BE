package fu.se184491.loadmaster_be.service.assistant.tool.data;

import com.fasterxml.jackson.annotation.JsonInclude;
import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementPriority;
import fu.se184491.loadmaster_be.constant.planning.DeliveryRequirementStatus;
import fu.se184491.loadmaster_be.dto.response.planning.DeliveryRequirementResponse;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTool;
import fu.se184491.loadmaster_be.service.assistant.tool.AssistantTurn;
import fu.se184491.loadmaster_be.service.assistant.tool.ToolResults;
import fu.se184491.loadmaster_be.service.planning.DeliveryRequirementService;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Danh sách yêu cầu giao của công ty, như màn {@code /yeu-cau-giao}: cùng hàm của {@code GET /api/delivery-requirements}
 * ({@code DELIVERY_READ} — điều phối viên và quản lý công ty), lọc theo trạng thái, ưu tiên, khoảng hạn và chữ tìm
 * ({@code search}: tên khách, điểm đến, ghi chú, mã chuyến; chữ tìm của màn, chỉ trong công ty của người hỏi), hạn gần
 * nhất trước. Không trả mã số nội bộ, toạ độ hay mã kiện. Với điều phối viên dùng ứng dụng vẽ được thẻ đề xuất, dòng
 * chờ xếp chuyến mang thêm {@code ref}: ký hiệu của yêu cầu trong lượt, để máy chủ đổi về mã khi dựng thẻ.
 */
@Component
@RequiredArgsConstructor
public class RequirementsListTool implements AssistantTool {

    /** Trạng thái lọc được: {@code PARTIAL} là giao thiếu (suy lúc đọc, như màn). */
    static final Set<String> STATUSES = Set.of("PENDING", "ASSIGNED", "IN_TRIP", "PARTIAL");

    /** Độ dài tối đa của chữ tìm (sau khi bỏ khoảng trắng hai đầu); dài hơn là {@code INVALID_FILTER}. */
    static final int MAX_SEARCH_LENGTH = 100;

    private final CurrentUserService currentUser;
    private final DeliveryRequirementService requirements;

    /**
     * Một yêu cầu giao; {@code status} PARTIAL khi kho bỏ bớt kiện. {@code ref}: ký hiệu trong lượt, chỉ có ở dòng
     * {@code PENDING} chưa có chuyến (kể cả dòng giao thiếu được đưa lại hàng chờ) cho điều phối viên trên ứng dụng vẽ
     * được thẻ đề xuất.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Requirement(String ref, String customerName, String destination, LocalDateTime deadline,
                              DeliveryRequirementPriority priority, String status, Integer receivedPackages,
                              Integer expectedPackages, Integer droppedPackages, String tripCode) {
    }

    @Override
    public Set<UserRole> roles() {
        return EnumSet.of(UserRole.DISPATCHER, UserRole.MANAGER);
    }

    @Tool(name = "list_delivery_requirements", description = """
            Yêu cầu giao của công ty như màn Yêu cầu giao, hạn gần nhất trước, tối đa 30 dòng kèm total là tổng \
            số khớp bộ lọc. Mỗi dòng: khách hàng, điểm đến, hạn giao, ưu tiên (LOW thấp, NORMAL bình thường, HIGH \
            cao, URGENT khẩn), trạng thái (PENDING chờ xếp chuyến, ASSIGNED đã vào chuyến, IN_TRIP xe đang chở, \
            PARTIAL giao thiếu vì kho bỏ bớt kiện), số kiện đã nhận / dự kiến, số kiện bị bỏ và mã chuyến. ref là \
            ký hiệu của yêu cầu trong lượt này, chỉ để đưa vào propose_assign_requirements; không viết ref cho \
            người dùng. Bộ lọc sai giá trị trả lỗi INVALID_FILTER. Dùng khi hỏi còn bao nhiêu yêu cầu chờ, yêu cầu \
            nào sắp tới hạn hay yêu cầu khẩn. Khi total lớn hơn số dòng trả về, muốn tìm một khách hay một chuyến \
            cụ thể thì tìm bằng search thay vì đọc hết danh sách.""")
    public Object listDeliveryRequirements(
            @ToolParam(required = false, description = "Trạng thái: PENDING, ASSIGNED, IN_TRIP hoặc PARTIAL; bỏ trống là mọi trạng thái")
            String status,
            @ToolParam(required = false, description = "Ưu tiên: LOW, NORMAL, HIGH hoặc URGENT; bỏ trống là mọi mức")
            String priority,
            @ToolParam(required = false, description = "Hạn từ ngày (yyyy-MM-dd, tính cả ngày đó)")
            String deadlineFrom,
            @ToolParam(required = false, description = "Hạn tới ngày (yyyy-MM-dd, tính cả ngày đó)")
            String deadlineTo,
            @ToolParam(required = false, description = "Chữ cần tìm: tên khách, điểm đến, ghi chú hay mã chuyến, không cần dấu; bỏ trống là mọi yêu cầu")
            String search,
            ToolContext context) {
        AssistantTurn turn = AssistantTurn.of(context);
        String statusCode = code(status);
        String priorityCode = code(priority);
        String text = search == null || search.isBlank() ? null : search.strip();
        if (text != null && text.length() > MAX_SEARCH_LENGTH) {
            return ToolResults.error(ToolResults.INVALID_FILTER);
        }
        LocalDateTime from;
        LocalDateTime to;
        try {
            from = day(deadlineFrom);
            LocalDateTime toDay = day(deadlineTo);
            to = toDay == null ? null : toDay.plusDays(1);
        } catch (DateTimeParseException e) {
            return ToolResults.error(ToolResults.INVALID_FILTER);
        }
        if ((statusCode != null && !STATUSES.contains(statusCode))
                || (priorityCode != null && !isPriority(priorityCode))
                || (from != null && to != null && !from.isBefore(to))) {
            return ToolResults.error(ToolResults.INVALID_FILTER);
        }
        Page<DeliveryRequirementResponse> page = requirements.search(currentUser.getCurrentCompanyId(), text,
                statusCode, priorityCode, from, to, true,
                PageRequest.of(0, ToolResults.LIST_ROWS, Sort.by("deadline")));
        // Ký hiệu chỉ cho điều phối viên trên ứng dụng vẽ được thẻ; quản lý và ứng dụng cũ nhận đúng kết quả cũ
        boolean withRefs = turn.scope().roles().contains(UserRole.DISPATCHER) && turn.scope().showsProposals();
        List<Requirement> rows = page.getContent().stream().map(row -> rowOf(row, withRefs ? turn : null)).toList();
        return ToolResults.list(rows, page.getTotalElements());
    }

    /** @param refTurn lượt cấp ký hiệu cho dòng chờ xếp chuyến, hoặc {@code null}: không dòng nào có ký hiệu */
    private static Requirement rowOf(DeliveryRequirementResponse requirement, AssistantTurn refTurn) {
        boolean partial = Boolean.TRUE.equals(requirement.getShortDelivered());
        Integer dropped = requirement.getDroppedPackageCount() != null && requirement.getDroppedPackageCount() > 0
                ? requirement.getDroppedPackageCount() : null;
        // Chờ xếp chuyến là PENDING chưa có chuyến, như điều kiện của API gán; cờ giao thiếu chỉ là cách màn gọi tên nó
        boolean waiting = requirement.getStatus() == DeliveryRequirementStatus.PENDING
                && requirement.getTripCode() == null;
        if (refTurn != null) {
            // Mọi dòng đã đưa cho mô hình, không chỉ dòng có ký hiệu: ký hiệu nằm sẵn trong chữ thật của chúng không bị thay
            refTurn.noteShown(requirement.getCustomerName(), requirement.getDestination());
        }
        String ref = refTurn != null && waiting && requirement.getId() != null
                ? refTurn.refFor(requirement.getId(), requirement.getCustomerName(), requirement.getDestination())
                : null;
        return new Requirement(ref, requirement.getCustomerName(), requirement.getDestination(),
                requirement.getDeadline(), requirement.getPriority(),
                partial ? "PARTIAL" : requirement.getStatus() == null ? null : requirement.getStatus().name(),
                requirement.getReceivedPackageCount(), requirement.getExpectedPackageCount(), dropped,
                requirement.getTripCode());
    }

    private static String code(String value) {
        return value == null || value.isBlank() ? null : value.strip().toUpperCase(Locale.ROOT);
    }

    private static boolean isPriority(String value) {
        for (DeliveryRequirementPriority priority : DeliveryRequirementPriority.values()) {
            if (priority.name().equals(value)) {
                return true;
            }
        }
        return false;
    }

    private static LocalDateTime day(String value) {
        return value == null || value.isBlank() ? null : LocalDate.parse(value.strip()).atStartOfDay();
    }
}
