package fu.se184491.loadmaster_be.dto.response;

import java.util.List;

/**
 * Returned after successfully confirming a batch package import.
 *
 * @param totalImported number of packages persisted
 * @param packageIds    IDs of the newly created CargoPackage records
 * @param orderId       transport order created for this batch, if any
 * @param packages      system package codes (unique) paired with Excel customer codes (may duplicate)
 */
public record ImportConfirmResult(
        int totalImported,
        List<Long> packageIds,
        Long orderId,
        List<ImportedPackage> packages
) {
    public record ImportedPackage(Long id, String packageCode, String customerPackageCode) {}

    public ImportConfirmResult(int totalImported, List<Long> packageIds) {
        this(totalImported, packageIds, null, List.of());
    }

    public ImportConfirmResult(int totalImported, List<Long> packageIds, Long orderId) {
        this(totalImported, packageIds, orderId, List.of());
    }
}
