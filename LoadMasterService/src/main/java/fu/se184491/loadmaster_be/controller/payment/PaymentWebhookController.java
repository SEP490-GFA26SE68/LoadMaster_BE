package fu.se184491.loadmaster_be.controller.payment;

import fu.se184491.loadmaster_be.helpers.LogMasks;
import fu.se184491.loadmaster_be.client.VnPayClient;
import fu.se184491.loadmaster_be.config.FrontendUrls;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.payment.MockCheckoutAccess;
import fu.se184491.loadmaster_be.service.payment.PaymentCallbackHandler;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.HashMap;
import java.util.Map;

@RestController
@RequiredArgsConstructor
@Slf4j
public class PaymentWebhookController {

    private final PaymentCallbackHandler paymentCallbackHandler;
    private final VnPayClient vnPayClient;
    private final MockCheckoutAccess mockCheckoutAccess;

    @Value(FrontendUrls.URL)
    private String frontendUrl = FrontendUrls.DEFAULT;

    @PostMapping("/webhook/vnpay")
    public ResponseEntity<Map<String, String>> handleVnPayWebhookPost(@RequestParam Map<String, String> allParams) {
        log.info("Received VNPay webhook (POST): {}", LogMasks.vnpayParams(allParams));
        Map<String, String> response = paymentCallbackHandler.handleVnPayCallback(allParams);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/webhook/vnpay")
    public ResponseEntity<Map<String, String>> handleVnPayWebhookGet(@RequestParam Map<String, String> allParams) {
        log.info("Received VNPay webhook (GET): {}", LogMasks.vnpayParams(allParams));
        Map<String, String> response = paymentCallbackHandler.handleVnPayCallback(allParams);
        return ResponseEntity.ok(response);
    }

    @GetMapping("/webhook/vnpay-return")
    public ResponseEntity<Void> handleVnPayReturn(@RequestParam Map<String, String> allParams) {
        log.info("Received VNPay Return redirect: {}", LogMasks.vnpayParams(allParams));
        String txnRef = allParams.get("vnp_TxnRef");
        String status = isPaidOnReturn(allParams) ? "success" : "failed";

        String redirectUrl;
        if (txnRef != null && txnRef.startsWith("REG_")) {
            redirectUrl = FrontendUrls.join(frontendUrl, "/dang-ky-thanh-cong?orderCode="
                    + java.net.URLEncoder.encode(txnRef, java.nio.charset.StandardCharsets.UTF_8)
                    + "&paymentStatus=" + status);
        } else {
            redirectUrl = FrontendUrls.join(frontendUrl, "/goi-cuoc?paymentStatus=" + status
                    + (txnRef != null ? "&txnRef=" + java.net.URLEncoder.encode(txnRef, java.nio.charset.StandardCharsets.UTF_8) : ""));
        }

        return ResponseEntity.status(HttpStatus.FOUND)
                .location(URI.create(redirectUrl))
                .build();
    }

    /**
     * Khách quay về từ VNPay đã trả tiền chưa. Chữ ký sai là chưa; chữ ký đúng thì là đã trả khi VNPay báo mã 00
     * hoặc máy chủ đã ghi giao dịch là đã trả (IPN tới trước). VNPay báo đã trả mà máy chủ chưa ghi nhận được
     * (không tìm thấy đơn, lệch số tiền, lỗi xử lý) vẫn là đã trả: khách đã mất tiền nên không được báo thất bại
     * — lỗi đó nằm ở log để đội hỗ trợ đối soát.
     */
    private boolean isPaidOnReturn(Map<String, String> params) {
        String txnRef = params.get("vnp_TxnRef");
        String recorded;
        try {
            recorded = paymentCallbackHandler.handleVnPayCallback(params).get("RspCode");
            if ("97".equals(recorded)) {
                return false;
            }
        } catch (RuntimeException e) {
            log.error("VNPay return could not be processed for txnRef: {}", txnRef, e);
            if (!paymentCallbackHandler.isSignatureTrusted(params)) {
                return false;
            }
            recorded = null;
        }

        if ("00".equals(params.get("vnp_ResponseCode"))) {
            if (!"00".equals(recorded)) {
                log.error("VNPay reports txnRef {} as paid but it was not recorded (RspCode {})", txnRef, recorded);
            }
            return true;
        }
        return paymentCallbackHandler.isPaid(txnRef);
    }

    /**
     * Xác nhận thanh toán giả lập. Chỉ dùng được khi máy chủ bật cấu hình {@code vnpay.mock}; tắt cấu hình đó
     * (môi trường thật) thì endpoint trả "không tìm thấy giao dịch" và không đánh dấu giao dịch nào đã trả.
     * Giao dịch của công ty đòi đăng nhập (401) và chỉ công ty sở hữu giao dịch xác nhận được (công ty khác: 404);
     * giao dịch đăng ký trả phí {@code REG_…} của khách chưa có tài khoản thì không đòi đăng nhập.
     */
    @GetMapping("/api/payment/mock-checkout")
    public ResponseEntity<Map<String, Object>> mockCheckout(@RequestParam String txnRef) {
        if (!vnPayClient.isMock()) {
            log.warn("Rejected mock checkout for txnRef {}: vnpay.mock is disabled", txnRef);
            throw new AppException(ErrorCode.PAYMENT_TRANSACTION_NOT_FOUND);
        }
        mockCheckoutAccess.requireAllowed(txnRef);
        log.info("Executing mock checkout for txnRef: {}", txnRef);
        Map<String, String> mockParams = new HashMap<>();
        mockParams.put("vnp_TxnRef", txnRef);
        mockParams.put("vnp_ResponseCode", "00");

        Map<String, String> callbackResult = paymentCallbackHandler.handleVnPayCallback(mockParams);

        Map<String, Object> result = new HashMap<>();
        result.put("success", true);
        result.put("message", "Mock payment executed successfully");
        result.put("txnRef", txnRef);
        result.put("callbackResult", callbackResult);
        return ResponseEntity.ok(result);
    }
}
