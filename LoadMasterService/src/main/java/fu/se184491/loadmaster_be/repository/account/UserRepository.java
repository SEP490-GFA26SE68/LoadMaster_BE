package fu.se184491.loadmaster_be.repository.account;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.account.UserStatus;
import fu.se184491.loadmaster_be.constant.account.UserType;
import fu.se184491.loadmaster_be.entity.account.User;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface UserRepository extends
        JpaRepository<User, Long>,
        JpaSpecificationExecutor<User> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select u from User u where u.id = :id and u.company.id = :companyId")
    Optional<User> lockForAssignment(@Param("id") Long id, @Param("companyId") Long companyId);

    Optional<User> findByEmail(String email);

    List<User> findByCompanyId(Long companyId);

    List<User> findByCompanyIdIn(Collection<Long> companyIds);

    boolean existsByCompanyIdAndUserType(Long companyId, UserType userType);

    Optional<User> findByKeycloakId(String keycloakId);

    boolean existsByEmail(String email);

    boolean existsByPhoneNumber(String phoneNumber);

    boolean existsByPhoneNumberIn(java.util.Collection<String> phoneNumbers);

    List<User> findByCompanyIdAndUserRoleTypeAndStatus(Long companyId, UserRole userRole, UserStatus userStatus);

    List<User> findByStatusAndUpdatedAtBefore(UserStatus status, LocalDateTime updatedAtCutoff);

    List<User> findByUserRoleTypeInAndStatusOrderByFullNameAsc(java.util.Collection<UserRole> roles, UserStatus status);
}
