package fu.se184491.loadmaster_be.repository.cargo;

import fu.se184491.loadmaster_be.entity.cargo.PackageType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;

@Repository
public interface PackageTypeRepository extends JpaRepository<PackageType, Long>, org.springframework.data.jpa.repository.JpaSpecificationExecutor<PackageType> {
    List<PackageType> findByCompanyId(Long companyId);
    Page<PackageType> findByCompanyId(Long companyId, Pageable pageable);
    Optional<PackageType> findByIdAndCompanyId(Long id, Long companyId);

    /** Khoá loại kiện của công ty, chưa nạp entity (rỗng khi không có): lần đọc sau đó thấy số mới nhất. */
    @Query(value = "select id from package_types where id = :id and company_id = :companyId for no key update",
            nativeQuery = true)
    List<Long> lockIdsByCompany(@Param("companyId") Long companyId, @Param("id") Long id);

    boolean existsByCompanyIdAndTypeCodeIgnoreCase(
            Long companyId,
            String typeCode
    );

    Optional<PackageType> findByCompanyIdAndTypeCodeIgnoreCase(
            Long companyId,
            String typeCode
    );
    boolean existsByCompanyIdAndTypeCodeIgnoreCaseAndIdNot(
            Long companyId,
            String typeCode,
            Long id
    );
}
