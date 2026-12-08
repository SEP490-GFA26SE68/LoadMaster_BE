
package fu.se184491.loadmaster_be.service.cargo;

import fu.se184491.loadmaster_be.dto.request.cargo.PackageRequest;
import fu.se184491.loadmaster_be.dto.response.cargo.PackageResponse;
import fu.se184491.loadmaster_be.dto.response.cargo.PackageSourceGroupUpdateResponse;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;

public interface PackageService {

    // API cũ: tạo một kiện, giữ nguyên để tương thích.
    PackageResponse createPackage(
            Long companyId,
            PackageRequest request
    );

    // API mới: tạo nhiều kiện theo quantity.
    List<PackageResponse> createPackages(
            Long companyId,
            PackageRequest request
    );

    PackageResponse updatePackage(
            Long companyId,
            Long id,
            PackageRequest request
    );

    /**
     * Sửa thông số mọi kiện cùng mã gốc lúc tạo; không đổi mã kiện / barcode / QR từng kiện.
     * Kiện đã xếp, đã giao, hoàn trả hoặc đã hủy bị bỏ qua.
     */
    PackageSourceGroupUpdateResponse updatePackagesBySourceCode(
            Long companyId,
            String sourcePackageCode,
            PackageRequest request
    );

    PackageResponse getPackageById(
            Long companyId,
            Long id
    );

    /** Điều phối viên gỡ cờ thiếu / hỏng của kiện: kiện lại đưa được vào yêu cầu giao, chuyến. */
    PackageResponse clearFlag(
            Long companyId,
            Long id
    );

    /**
     * Nhân viên kho tìm thấy lại kiện mang cờ "Không tìm thấy": gỡ cờ và ghi {@code PACKAGE_FOUND} để điều phối viên được báo.
     * Kiện không mang cờ đó: {@code PACKAGE_NOT_FLAGGED}.
     */
    PackageResponse reportFound(
            Long companyId,
            Long id
    );

    void deletePackage(
            Long companyId,
            Long id
    );

    Page<PackageResponse> searchPackages(Long companyId, Long orderId, Long packageTypeId, String packageCode,
        String search, fu.se184491.loadmaster_be.constant.cargo.PackageStatus status,
        fu.se184491.loadmaster_be.constant.cargo.HandlingClass handlingClass, Pageable pageable);

    Page<PackageResponse> searchPackages(
            Long companyId,
            Long orderId,
            Long packageTypeId,
            String packageCode,
            String search,
            fu.se184491.loadmaster_be.constant.cargo.PackageStatus status,
            fu.se184491.loadmaster_be.constant.cargo.HandlingClass handlingClass,
            Pageable pageable,
            Long deliveryRequirementId
    );

    /** Exact business code after trim/case normalization, always scoped by company. */
    Page<PackageResponse> getAllPackages(Long companyId, Long orderId, Long packageTypeId,
                                         String packageCode, Pageable pageable);

    Page<PackageResponse> getAllPackages(
            Long companyId,
            Long orderId,
            Long packageTypeId,
            Pageable pageable
    );

    List<PackageResponse> getPackagesByIds(
            Long companyId,
            List<Long> ids
    );
}
