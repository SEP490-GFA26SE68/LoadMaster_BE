package fu.se184491.loadmaster_be.dto.request.account;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.company.Region;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateUserRequest(

        @NotBlank(message = "Email không được để trống")
        @Email(message = "Email không đúng định dạng")
        @Size(max = 150, message = "Email không được vượt quá 150 ký tự")
        String email,

        @NotBlank(message = "Họ tên không được để trống")
        @Size(max = 150, message = "Họ tên không được vượt quá 150 ký tự")
        String fullName,

        @Size(max = 20, message = "Số điện thoại không được vượt quá 20 ký tự")
        String phoneNumber,
        Long companyId,

        @NotNull(message = "Vai trò không được để trống")
        UserRole role,
        Region region
) {
    public CreateUserRequest {
        if (role == UserRole.MANAGER) region = null;
    }

    public CreateUserRequest(String email, String fullName, String phoneNumber, Long companyId, UserRole role) {
        this(email, fullName, phoneNumber, companyId, role, null);
    }

    @AssertTrue(message = "Nhân viên cần có vùng làm việc")
    public boolean isRegionValid() {
        return role == null || !role.requiresWorkRegion() || region != null;
    }
}