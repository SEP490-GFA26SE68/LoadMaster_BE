package fu.se184491.loadmaster_be.dto.response.driver;

import fu.se184491.loadmaster_be.constant.driver.ProofFileKind;

import java.time.Instant;
import java.util.List;

/** Bằng chứng giao hàng của một điểm; nội dung ảnh đọc riêng theo mã file. */
public record DeliveryProofResponse(
        Long stopId,
        Integer stopSequence,
        String stopName,
        String recipientName,
        String capturedByName,
        Instant capturedAt,
        List<FileInfo> files
) {

    public record FileInfo(long id, ProofFileKind kind, String contentType, int sizeBytes) {
    }
}
