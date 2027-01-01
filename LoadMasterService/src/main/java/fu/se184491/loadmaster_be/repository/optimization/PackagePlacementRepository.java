package fu.se184491.loadmaster_be.repository.optimization;

import fu.se184491.loadmaster_be.constant.cargo.HandlingClass;
import fu.se184491.loadmaster_be.constant.cargo.PackagingKind;
import fu.se184491.loadmaster_be.entity.optimization.PackagePlacement;
import fu.se184491.loadmaster_be.service.cargo.CargoMarks;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface PackagePlacementRepository extends JpaRepository<PackagePlacement, Long> {

    List<PackagePlacement> findByLoadPlanId(Long loadPlanId);

    List<PackagePlacement> findByLoadPlanIdAndPinnedTrue(Long loadPlanId);

    Optional<PackagePlacement> findByIdAndLoadPlanId(Long id, Long loadPlanId);

    List<PackagePlacement> findByLoadPlanIdOrderByStepSequenceAsc(Long loadPlanId);

    /** Chỗ xếp kèm giá trị thô để ghi dấu hàng của kiện. */
    interface PlacementMarksRow {
        PackagePlacement getPlacement();

        HandlingClass getHandlingClass();

        Boolean getTypeFragile();

        Integer getFragilityLevel();

        Boolean getUprightOnly();

        PackagingKind getPackagingKind();

        default CargoMarks marks() {
            return CargoMarks.of(getHandlingClass() == null ? null : getHandlingClass().name(), getTypeFragile(),
                    getFragilityLevel(), getUprightOnly(),
                    getPackagingKind() == null ? null : getPackagingKind().name());
        }
    }

    /**
     * Chỗ xếp của phương án theo thứ tự xếp, kèm dấu hàng của kiện. Một câu lệnh, và không nạp loại kiện hay hồ sơ xếp:
     * đọc qua thực thể thì mỗi kiện thành thêm một câu lệnh.
     */
    @Query("""
            select p as placement, c.handlingClass as handlingClass, t.isFragile as typeFragile,
                   profile.fragilityLevel as fragilityLevel, profile.uprightOnly as uprightOnly,
                   c.packagingKind as packagingKind
            from PackagePlacement p
            left join p.cargoPackage c
            left join c.packageType t
            left join CargoPackagePackingProfile profile on profile.cargoPackage = c
            where p.loadPlan.id = :loadPlanId
            order by p.stepSequence asc
            """)
    List<PlacementMarksRow> findWithMarksByLoadPlanId(@Param("loadPlanId") Long loadPlanId);

    /** Tiến độ của kho với một phương án: tổng chỗ xếp, số kiện đã soạn, số kiện đã lên xe. */
    interface LoadingProgressRow {
        Long getLoadPlanId();

        Long getTotal();

        Long getStaged();

        Long getLoaded();
    }

    /**
     * Tiến độ soạn / xếp của nhiều phương án trong một câu lệnh, cùng luật đếm với phiên xếp: đã soạn là kiện có dòng
     * soạn của chính chuyến đó; đã lên xe là chỗ xếp đã xác nhận hoặc ghi sai lệch, trừ kiện hỏng bỏ lại kho.
     * Phương án không có chỗ xếp nào thì không có dòng.
     */
    @Query("""
            select plan.id as loadPlanId, count(p.id) as total,
                   sum(case when exists (select s.id from StagingConfirmation s
                                         where s.trip.id = job.trip.id and s.cargoPackage.id = p.cargoPackage.id)
                            then 1 else 0 end) as staged,
                   sum(case when (exists (select c.id from PlacementConfirmation c where c.placement.id = p.id)
                                  or exists (select d.id from Deviation d where d.placement.id = p.id))
                             and not exists (select h.id from LoadingDamage h where h.placement.id = p.id
                                 and h.outcome = fu.se184491.loadmaster_be.constant.warehouse.DamageOutcome.LEFT_OUT)
                            then 1 else 0 end) as loaded
            from PackagePlacement p
            join p.loadPlan plan
            join plan.job job
            where plan.id in :loadPlanIds
            group by plan.id
            """)
    List<LoadingProgressRow> countLoadingProgress(@Param("loadPlanIds") Collection<Long> loadPlanIds);
}
