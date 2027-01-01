package fu.se184491.loadmaster_be.dto.request.account;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.constant.company.Region;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateUserRequest(
        @NotBlank(message = "Họ tên không được để trống")
        @Size(max = 150, message = "Họ tên không được vượt quá 150 ký tự")
        String fullName,

        @Size(max = 20, message = "Số điện thoại không được vượt quá 20 ký tự")
        String phoneNumber,

        UserRole role,

        Long companyId,

        @Email(message = "Email không đúng định dạng")
        @Size(max = 150, message = "Email không được vượt quá 150 ký tự")
        String email,

        Region region
) {
    public UpdateUserRequest(String fullName, String phoneNumber, UserRole role, Long companyId, String email) {
        this(fullName, phoneNumber, role, companyId, email, null);
    }

    public UpdateUserRequest(String fullName, String phoneNumber, UserRole role) {
        this(fullName, phoneNumber, role, null, null);
    }

    public UpdateUserRequest(String fullName, String phoneNumber, UserRole role, Long companyId) {
        this(fullName, phoneNumber, role, companyId, null);
    }
}

