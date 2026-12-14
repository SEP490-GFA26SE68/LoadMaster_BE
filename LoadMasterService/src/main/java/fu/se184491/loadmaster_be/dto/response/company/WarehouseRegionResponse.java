package fu.se184491.loadmaster_be.dto.response.company;

import fu.se184491.loadmaster_be.constant.company.Region;

public record WarehouseRegionResponse(Region region, int monthly, String effectiveFrom, String locality) {}
