package fu.se184491.loadmaster_be.client;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.exception.AppException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ApiboxClientTest {
    @Test
    void previewsMonthlyWageForSelectedWardAndDate() {
        var http = new RestTemplate();
        var server = MockRestServiceServer.createServer(http);
        server.expect(requestTo("https://apibox.io.vn/v1/vn-min-wage?province=56&ward=22366&date=2027-01-01"))
                .andRespond(withSuccess("""
                        {"date":"2027-01-01","results":[{"ward_code":"22366","region":"II","monthly":5080000,
                         "from_next_decree":{"monthly":9999999}}],"effective_from":"2027-01-01"}
                        """, MediaType.APPLICATION_JSON));
        var client = new ApiboxClient(http, "https://apibox.io.vn", "test-key");
        var preview = client.lookupWage("56", "22366", "2027-01-01");
        assertEquals(Region.II, preview.region());
        assertEquals(5080000, preview.monthly());
        assertEquals("2027-01-01", preview.effectiveFrom());
        server.verify();
    }

    @Test
    void rejectsStaleWageResult() {
        var http = new RestTemplate();
        var server = MockRestServiceServer.createServer(http);
        server.expect(requestTo("https://apibox.io.vn/v1/vn-min-wage?province=56&ward=22366&date=2027-01-01"))
                .andRespond(withSuccess("""
                        {"date":"2026-12-13","results":[{"region":"II","monthly":4730000}],"effective_from":"2026-01-01"}
                        """, MediaType.APPLICATION_JSON));
        var client = new ApiboxClient(http, "https://apibox.io.vn", "test-key");
        assertThrows(AppException.class, () -> client.lookupWage("56", "22366", "2027-01-01"));
        server.verify();
    }

    @Test
    void readsWardResultAndIgnoresUpcomingDecree() {
        RestTemplate http = new RestTemplate();
        var server = MockRestServiceServer.createServer(http);
        server.expect(requestTo("https://apibox.io.vn/v1/vn-min-wage?province=56&ward=22366&date=2027-01-01"))
                .andExpect(method(HttpMethod.GET)).andRespond(withSuccess("""
            {"results":[{"ward_code":"22366","region":"II","from_next_decree":{"region":"I"}}]}
            """, MediaType.APPLICATION_JSON));
        var client = new ApiboxClient(http, "https://apibox.io.vn", "test-key");
        assertEquals(Region.II, client.lookupRegion("56", "22366", "2027-01-01"));
        server.verify();
    }

    @Test
    void rejectsAmbiguousWardEvenWhenTopLevelHasRegion() {
        RestTemplate http = new RestTemplate();
        var server = MockRestServiceServer.createServer(http);
        server.expect(requestTo("https://apibox.io.vn/v1/vn-min-wage?province=56&ward=22366"))
                .andExpect(method(HttpMethod.GET)).andRespond(withSuccess("""
            {"region":"I","results":[{"region":"II"},{"region":"III"}]}
            """, MediaType.APPLICATION_JSON));
        var client = new ApiboxClient(http, "https://apibox.io.vn", "test-key");
        assertThrows(AppException.class, () -> client.lookupRegion("56", "22366", null));
        server.verify();
    }

    @Test
    void throwsWhenApiKeyIsMissing() {
        RestTemplate restTemplate = new RestTemplate();
        ApiboxClient client = new ApiboxClient(restTemplate, "https://apibox.io.vn", "");

        assertThrows(AppException.class, () -> client.lookupRegion("Khánh Hòa", "Phường Nha Trang", "2026-12-13"));
    }

    @Test
    void parsesRegionFromSuccessfulResponse() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        server.expect(requestTo("https://apibox.io.vn/v1/vn-min-wage?province=Kh%C3%A1nh%20H%C3%B2a&ward=Ph%C6%B0%E1%BB%9Dng%20Nha%20Trang&date=2026-12-13"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"region\":\"II\",\"effectiveFrom\":\"2026-01-01\"}", MediaType.APPLICATION_JSON));

        ApiboxClient client = new ApiboxClient(restTemplate, "https://apibox.io.vn", "test-key");
        Region region = client.lookupRegion("Khánh Hòa", "Phường Nha Trang", "2026-12-13");

        assertEquals(Region.II, region);
        server.verify();
    }

    @Test
    void throwsWhenApiboxReturnsQuotaError() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.createServer(restTemplate);
        server.expect(requestTo("https://apibox.io.vn/v1/vn-min-wage?province=Kh%C3%A1nh%20H%C3%B2a&ward=Ph%C6%B0%E1%BB%9Dng%20Nha%20Trang&date=2026-12-13"))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        ApiboxClient client = new ApiboxClient(restTemplate, "https://apibox.io.vn", "test-key");
        assertThrows(AppException.class, () -> client.lookupRegion("Khánh Hòa", "Phường Nha Trang", "2026-12-13"));
    }
}
