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
    void readsNationalRatesArrayAndUpcomingMaps() {
        var http = new RestTemplate();
        var server = MockRestServiceServer.createServer(http);
        server.expect(requestTo("https://apibox.io.vn/v1/vn-min-wage?date=2026-12-15"))
                .andRespond(withSuccess("""
                        {"date":"2026-12-15","rates":[
                          {"region":"I","monthly":5310000,"hourly":25500},
                          {"region":"II","monthly":4730000,"hourly":22700},
                          {"region":"III","monthly":4140000,"hourly":20000},
                          {"region":"IV","monthly":3700000,"hourly":17800}],
                         "decree":"293/2025/NĐ-CP","effective_from":"2026-01-01","effective_to":"2026-12-31",
                         "reviewed":"2026-11-11","note":"Pass ward",
                         "upcoming":{"decree":"399/2026/NĐ-CP","effective_from":"2027-01-01",
                           "monthly":{"I":5700000,"II":5080000,"III":4450000,"IV":4040000},
                           "hourly":{"I":27400,"II":24400,"III":21400,"IV":19400}}}
                        """, MediaType.APPLICATION_JSON));
        var rows = new ApiboxClient(http, "https://apibox.io.vn", "test-key")
                .minimumWages(java.time.LocalDate.parse("2026-12-15"));
        assertEquals(8, rows.size());
        assertEquals(5310000, rows.getFirst().getMonthly());
        assertEquals(22700, rows.get(1).getHourly());
        assertEquals(4450000, rows.get(6).getMonthly());
        assertEquals(19400, rows.getLast().getHourly());
        server.verify();
    }

    @Test
    void rejectsDuplicateRegionBeforeSaving() {
        var http = new RestTemplate();
        MockRestServiceServer.createServer(http).expect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"date":"2026-12-15","decree":"current","effective_from":"2026-01-01","rates":[
                          {"region":"I","monthly":5310000,"hourly":25500},
                          {"region":"II","monthly":4730000,"hourly":22700},
                          {"region":"III","monthly":4140000,"hourly":20000},
                          {"region":"IV","monthly":3700000,"hourly":17800},
                          {"region":"IV","monthly":3700000,"hourly":17800}]}
                        """, MediaType.APPLICATION_JSON));
        var client = new ApiboxClient(http, "https://apibox.io.vn", "test-key");
        assertThrows(AppException.class, () -> client.minimumWages(java.time.LocalDate.parse("2026-12-15")));
    }

    @Test
    void reportsQuotaSeparatelyFromAnInvalidWageTable() {
        var http = new RestTemplate();
        MockRestServiceServer.createServer(http).expect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        var client = new ApiboxClient(http, "https://apibox.io.vn", "test-key");
        var error = assertThrows(AppException.class, () -> client.minimumWages(java.time.LocalDate.parse("2026-12-01")));
        assertEquals(java.util.Map.of("reason", "LIMIT"), error.getDetails());
    }

    @Test
    void fetchesNationalRatesWithoutSendingEmployeeOrWarehouseData() {
        var http = new RestTemplate();
        var server = MockRestServiceServer.createServer(http);
        server.expect(requestTo("https://apibox.io.vn/v1/vn-min-wage?date=2026-12-01"))
                .andRespond(withSuccess("""
                        {"date":"2026-12-01","decree":"current","effective_from":"2026-01-01",
                         "monthly":{"I":5310000,"II":4730000,"III":4140000,"IV":3700000},
                         "hourly":{"I":25500,"II":22700,"III":20000,"IV":17800},
                         "upcoming":{"decree":"next","effective_from":"2027-01-01",
                         "monthly":{"I":5700000,"II":5080000,"III":4450000,"IV":4040000},
                         "hourly":{"I":27400,"II":24400,"III":21400,"IV":19400}}}
                        """, MediaType.APPLICATION_JSON));
        var client = new ApiboxClient(http, "https://apibox.io.vn", "test-key");
        var rows = client.minimumWages(java.time.LocalDate.parse("2026-12-01"));
        assertEquals(8, rows.size());
        assertEquals(25500, rows.getFirst().getHourly());
        assertEquals(5700000, rows.get(4).getMonthly());
        assertEquals(19400, rows.getLast().getHourly());
        server.verify();
    }

    @Test
    void rejectsAnIncompleteDecreeBeforeSaving() {
        var http = new RestTemplate();
        MockRestServiceServer.createServer(http)
                .expect(method(HttpMethod.GET)).andRespond(withSuccess("""
                        {"date":"2026-12-01","decree":"bad","effective_from":"2026-01-01",
                         "monthly":{"I":1},"hourly":{"I":1}}
                        """, MediaType.APPLICATION_JSON));
        var client = new ApiboxClient(http, "https://apibox.io.vn", "test-key");
        var error = assertThrows(AppException.class, () -> client.minimumWages(java.time.LocalDate.parse("2026-12-01")));
        assertEquals(java.util.Map.of("reason", "DATA"), error.getDetails());
    }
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
