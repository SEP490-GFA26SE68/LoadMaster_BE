package fu.se184491.loadmaster_be.dto.response.company;

import fu.se184491.loadmaster_be.constant.company.Region;

/** Thông tin tối thiểu để chọn kho đích cho chuyến liên vùng. */
public record TripDestinationResponse(Long id, String warehouseName, Region region) {
}
