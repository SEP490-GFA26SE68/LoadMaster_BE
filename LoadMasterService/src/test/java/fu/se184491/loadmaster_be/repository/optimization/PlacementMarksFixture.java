package fu.se184491.loadmaster_be.repository.optimization;

import fu.se184491.loadmaster_be.constant.cargo.HandlingClass;
import fu.se184491.loadmaster_be.constant.cargo.PackagingKind;
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;

import java.util.List;
import java.util.stream.Stream;

/** Dòng "chỗ xếp kèm dấu hàng" cho test giả repository. */
public record PlacementMarksFixture(PackagePlacement placement, HandlingClass handlingClass, Boolean typeFragile,
                                    Integer fragilityLevel, Boolean uprightOnly, PackagingKind packagingKind)
        implements PackagePlacementRepository.PlacementMarksRow {

    /** Kiện chưa khai bao bì. */
    public PlacementMarksFixture(PackagePlacement placement, HandlingClass handlingClass, Boolean typeFragile,
                                 Integer fragilityLevel, Boolean uprightOnly) {
        this(placement, handlingClass, typeFragile, fragilityLevel, uprightOnly, null);
    }

    /** Các chỗ xếp mà kiện không khai dấu nào ngoài loại hàng mặc định. */
    public static List<PackagePlacementRepository.PlacementMarksRow> plain(PackagePlacement... placements) {
        return Stream.of(placements)
                .<PackagePlacementRepository.PlacementMarksRow>map(placement ->
                        new PlacementMarksFixture(placement, HandlingClass.STANDARD, null, null, null))
                .toList();
    }

    @Override
    public PackagePlacement getPlacement() {
        return placement;
    }

    @Override
    public HandlingClass getHandlingClass() {
        return handlingClass;
    }

    @Override
    public Boolean getTypeFragile() {
        return typeFragile;
    }

    @Override
    public Integer getFragilityLevel() {
        return fragilityLevel;
    }

    @Override
    public Boolean getUprightOnly() {
        return uprightOnly;
    }

    @Override
    public PackagingKind getPackagingKind() {
        return packagingKind;
    }
}
