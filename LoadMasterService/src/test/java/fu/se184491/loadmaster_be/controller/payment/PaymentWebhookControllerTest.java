package fu.se184491.loadmaster_be.controller.payment;

import fu.se184491.loadmaster_be.client.VnPayClient;
import fu.se184491.loadmaster_be.config.security.WebSecurityConfig;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.payment.MockCheckoutAccess;
import fu.se184491.loadmaster_be.service.payment.PaymentCallbackHandler;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;

import static org.hamcrest.Matchers.endsWith;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PaymentWebhookController.class)
@Import(WebSecurityConfig.class)
@AutoConfigureMockMvc(addFilters = false)
public class PaymentWebhookControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PaymentCallbackHandler paymentCallbackHandler;

    @MockitoBean
    private JwtAuthenticationConverter jwtAuthenticationConverter;

    @MockitoBean
    private VnPayClient vnPayClient;

    @MockitoBean
    private MockCheckoutAccess mockCheckoutAccess;

    // FlaggedUserEnforcementFilter (WebSecurityConfig) cần bean này.
    @MockitoBean
    private CurrentUserService currentUserService;

    @Test
    @DisplayName("POST /webhook/vnpay - Returns callback response")
    void testPostVnPayWebhook() throws Exception {
        when(paymentCallbackHandler.handleVnPayCallback(anyMap()))
                .thenReturn(Map.of("RspCode", "00", "Message", "Confirm Success"));

        mockMvc.perform(post("/webhook/vnpay")
                        .param("vnp_TxnRef", "VNP_123")
                        .param("vnp_ResponseCode", "00"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.RspCode").value("00"))
                .andExpect(jsonPath("$.Message").value("Confirm Success"));
    }

    @Test
    @DisplayName("GET /api/payment/mock-checkout - vnpay.mock off: refuses with 404 and confirms nothing")
    void testMockCheckoutRefusedWhenMockConfigOff() throws Exception {
        when(vnPayClient.isMock()).thenReturn(false);

        mockMvc.perform(get("/api/payment/mock-checkout")
                        .param("txnRef", "MOCK_123"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_TRANSACTION_NOT_FOUND"));

        verify(paymentCallbackHandler, never()).handleVnPayCallback(anyMap());
    }

    @Test
    @DisplayName("GET /api/payment/mock-checkout - vnpay.mock on: simulates mock payment without a vnp_Mock flag")
    void testMockCheckout() throws Exception {
        when(vnPayClient.isMock()).thenReturn(true);
        when(paymentCallbackHandler.handleVnPayCallback(anyMap()))
                .thenReturn(Map.of("RspCode", "00", "Message", "Confirm Success"));

        mockMvc.perform(get("/api/payment/mock-checkout")
                        .param("txnRef", "MOCK_123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.txnRef").value("MOCK_123"));

        verify(paymentCallbackHandler).handleVnPayCallback(argThat(params ->
                "MOCK_123".equals(params.get("vnp_TxnRef")) && !params.containsKey("vnp_Mock")));
    }

    @Test
    @DisplayName("GET /api/payment/mock-checkout - not signed in: 401, confirms nothing")
    void testMockCheckoutRequiresLogin() throws Exception {
        when(vnPayClient.isMock()).thenReturn(true);
        doThrow(new AppException(ErrorCode.UNAUTHENTICATED)).when(mockCheckoutAccess).requireAllowed("MOCK_123");

        mockMvc.perform(get("/api/payment/mock-checkout")
                        .param("txnRef", "MOCK_123"))
                .andExpect(status().isUnauthorized());

        verify(paymentCallbackHandler, never()).handleVnPayCallback(anyMap());
    }

    @Test
    @DisplayName("GET /api/payment/mock-checkout - guest registration REG_ prefix: does not require login and confirms payment")
    void testMockCheckoutGuestRegistrationDoesNotRequireLogin() throws Exception {
        when(vnPayClient.isMock()).thenReturn(true);
        when(paymentCallbackHandler.handleVnPayCallback(anyMap()))
                .thenReturn(Map.of("RspCode", "00", "Message", "Confirm Success"));

        mockMvc.perform(get("/api/payment/mock-checkout")
                        .param("txnRef", "REG_ABC12345"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.txnRef").value("REG_ABC12345"))
                .andExpect(jsonPath("$.callbackResult.RspCode").value("00"));

        verify(mockCheckoutAccess).requireAllowed("REG_ABC12345");
        verify(paymentCallbackHandler).handleVnPayCallback(argThat(params ->
                "REG_ABC12345".equals(params.get("vnp_TxnRef"))));
    }

    @Test
    @DisplayName("GET /api/payment/mock-checkout - transaction of another company: 404, confirms nothing")
    void testMockCheckoutOfAnotherCompanyIsNotFound() throws Exception {
        when(vnPayClient.isMock()).thenReturn(true);
        doThrow(new AppException(ErrorCode.PAYMENT_TRANSACTION_NOT_FOUND))
                .when(mockCheckoutAccess).requireAllowed("MOCK_OTHER");

        mockMvc.perform(get("/api/payment/mock-checkout")
                        .param("txnRef", "MOCK_OTHER"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAYMENT_TRANSACTION_NOT_FOUND"));

        verify(paymentCallbackHandler, never()).handleVnPayCallback(anyMap());
    }

    @Test
    @DisplayName("GET /webhook/vnpay-return - Processes VNPay callback and redirects to FE /goi-cuoc")
    void testVnPayReturnRedirect() throws Exception {
        when(paymentCallbackHandler.handleVnPayCallback(anyMap()))
                .thenReturn(Map.of("RspCode", "00", "Message", "Confirm Success"));

        mockMvc.perform(get("/webhook/vnpay-return")
                        .param("vnp_TxnRef", "VNPAY_123")
                        .param("vnp_ResponseCode", "00"))
                .andExpect(status().is3xxRedirection());
    }

    private static final String REG = "REG_ABC12345";
    private static final String REG_PAGE = "/dang-ky-thanh-cong?orderCode=" + REG + "&paymentStatus=";
    private static final String BILLING_PAGE = "/goi-cuoc?paymentStatus=";

    private void returnsTo(String txnRef, String responseCode, String expected) throws Exception {
        mockMvc.perform(get("/webhook/vnpay-return")
                        .param("vnp_TxnRef", txnRef)
                        .param("vnp_ResponseCode", responseCode))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", endsWith(expected)));
    }

    private void callbackAnswers(String rspCode) {
        when(paymentCallbackHandler.handleVnPayCallback(anyMap())).thenReturn(Map.of("RspCode", rspCode));
    }

    @Test
    @DisplayName("GET /webhook/vnpay-return - guest paid: success, also when the IPN got there first")
    void testGuestReturnPaid() throws Exception {
        // IPN tới trước thì lượt trả về vẫn nhận RspCode 00 (đơn đã xong) và đơn đã lưu là đã trả
        callbackAnswers("00");
        returnsTo(REG, "00", REG_PAGE + "success");
        when(paymentCallbackHandler.isPaid(REG)).thenReturn(true);
        returnsTo(REG, "00", REG_PAGE + "success");
    }

    @Test
    @DisplayName("GET /webhook/vnpay-return - guest cancelled (24): failed, also when the cancel IPN got there first")
    void testGuestReturnCancelled() throws Exception {
        callbackAnswers("00");
        returnsTo(REG, "24", REG_PAGE + "failed");
        returnsTo(REG, "24", REG_PAGE + "failed");
    }

    @Test
    @DisplayName("GET /webhook/vnpay-return - order already paid: a later cancel in another tab still reads as success")
    void testReturnFollowsTheStoredPayment() throws Exception {
        callbackAnswers("00");
        when(paymentCallbackHandler.isPaid(REG)).thenReturn(true);
        when(paymentCallbackHandler.isPaid("VNPAY_123")).thenReturn(true);
        returnsTo(REG, "24", REG_PAGE + "success");
        returnsTo("VNPAY_123", "24", BILLING_PAGE + "success&txnRef=VNPAY_123");
    }

    @Test
    @DisplayName("GET /webhook/vnpay-return - invalid signature is never success, even for a paid order")
    void testReturnWithInvalidSignature() throws Exception {
        callbackAnswers("97");
        when(paymentCallbackHandler.isPaid(anyString())).thenReturn(true);
        returnsTo(REG, "00", REG_PAGE + "failed");
        returnsTo("VNPAY_123", "00", BILLING_PAGE + "failed&txnRef=VNPAY_123");
    }

    @Test
    @DisplayName("GET /webhook/vnpay-return - VNPay took the money but the order is unknown or the amount differs: not failed")
    void testReturnPaidButNotRecorded() throws Exception {
        for (String rspCode : java.util.List.of("01", "04")) {
            callbackAnswers(rspCode);
            returnsTo(REG, "00", REG_PAGE + "success");
            returnsTo("VNPAY_123", "00", BILLING_PAGE + "success&txnRef=VNPAY_123");
            returnsTo(REG, "24", REG_PAGE + "failed");
        }
    }

    @Test
    @DisplayName("GET /webhook/vnpay-return - processing error: redirects by signature and code instead of a JSON error")
    void testReturnWhenProcessingFails() throws Exception {
        when(paymentCallbackHandler.handleVnPayCallback(anyMap()))
                .thenThrow(new AppException(ErrorCode.INTERNAL_SERVER_ERROR));
        when(paymentCallbackHandler.isSignatureTrusted(anyMap())).thenReturn(true);
        returnsTo(REG, "00", REG_PAGE + "success");
        returnsTo(REG, "24", REG_PAGE + "failed");
        when(paymentCallbackHandler.isSignatureTrusted(anyMap())).thenReturn(false);
        returnsTo(REG, "00", REG_PAGE + "failed");
    }

    @Test
    @DisplayName("GET /webhook/vnpay-return - company: paid is success, cancelled is failed")
    void testCompanyReturn() throws Exception {
        callbackAnswers("00");
        returnsTo("VNPAY_123", "00", BILLING_PAGE + "success&txnRef=VNPAY_123");
        returnsTo("VNPAY_123", "24", BILLING_PAGE + "failed&txnRef=VNPAY_123");
    }
}
