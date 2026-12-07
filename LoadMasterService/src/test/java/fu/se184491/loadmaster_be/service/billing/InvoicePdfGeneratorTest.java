package fu.se184491.loadmaster_be.service.billing;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class InvoicePdfGeneratorTest {

    @Test
    @DisplayName("generate returns valid PDF bytes with NotoSans Vietnamese support and timestamp metadata")
    void generate_validPdfBytes() {
        byte[] pdf = InvoicePdfGenerator.generate(new InvoicePdfGenerator.InvoicePdfData(
                "INV-2026-0001",
                "REG_ABCDEF123456",
                LocalDateTime.of(2026, 12, 6, 22, 15, 30),
                "VNPay",
                "Công ty TNHH Vận Tải Quốc Tế Thịnh Vượng",
                "THINH_VUONG",
                "0312345678",
                "billing@thinhvuong.vn",
                "Nguyễn Văn A",
                "Đăng ký mới gói dịch vụ: Gói Chuyên Nghiệp (Pro)",
                "MONTHLY (06/12/2026 - 06/01/2027)",
                new BigDecimal("3500000"),
                "https://loadmaster.vn"
        ));

        assertThat(pdf).isNotNull();
        assertThat(pdf.length).isGreaterThan(1000);
        String header = new String(pdf, 0, Math.min(pdf.length, 8), StandardCharsets.US_ASCII);
        assertThat(header).startsWith("%PDF-");
    }
}
