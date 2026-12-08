package fu.se184491.loadmaster_be.dto.response.cargo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PackageSourceGroupUpdateResponse {

    private String sourcePackageCode;
    private int updatedCount;
    private int skippedCount;
    private List<PackageResponse> updated;
}
