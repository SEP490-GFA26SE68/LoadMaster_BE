package fu.se184491.loadmaster_be.dto.response.driver;

/** Việc app tài xế làm được với máy chủ này; app ẩn phần máy chủ chưa bật (bảng của nó chưa có). */
public record DriverCapabilitiesResponse(boolean deliveryProof, boolean offlineReplay) {
}
