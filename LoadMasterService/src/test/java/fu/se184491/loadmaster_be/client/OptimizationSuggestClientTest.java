package fu.se184491.loadmaster_be.client;

import fu.se184491.loadmaster_be.client.OptimizationSuggestClient.Row;
import fu.se184491.loadmaster_be.service.security.ServiceTokenProvider;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/** Lời gọi lớp 2 của gợi ý xe: mọi lỗi thành rỗng — nơi gọi rơi về lớp 1, không bao giờ 5xx (thiết kế G6). */
class OptimizationSuggestClientTest {

    private static final String OK = """
            {"success": true, "data": {"packing_checked": true, "elapsed_ms": 120, "results": [
              {"vehicle_id": 3, "result": "FULL", "placed": 6, "total": 6, "build": "BASIC1", "seconds": 0.1},
              {"vehicle_id": 2, "result": "SHORT", "placed": 4, "total": 6, "build": "M9", "seconds": 0.2},
              {"vehicle_id": 9, "result": "WHAT", "placed": 1, "total": 6},
              {"vehicle_id": 1, "result": "CANNOT_FIT", "placed": 0, "total": 6}]}}
            """;

    private final ServiceTokenProvider tokens = mock(ServiceTokenProvider.class);

    private OptimizationSuggestClient client(RestClient.Builder builder) {
        when(tokens.getOptimizationServiceToken()).thenReturn("svc-token");
        return new OptimizationSuggestClient(builder.baseUrl("http://optimize").build(), tokens);
    }

    @Test
    void readsTheRowsOfKnownResults() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo("http://optimize" + OptimizationSuggestClient.PATH))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer svc-token"))
                .andExpect(content().json("{\"company_id\": 1, \"trip_id\": 10, \"vehicle_ids\": [1, 2, 3]}"))
                .andRespond(withSuccess(OK, MediaType.APPLICATION_JSON));

        Optional<List<Row>> rows = client(builder).suggest(Map.of("company_id", 1, "trip_id", 10,
                "vehicle_ids", List.of(1, 2, 3)));

        server.verify();
        assertThat(rows).hasValue(List.of(new Row(3, "FULL", 6, 6), new Row(2, "SHORT", 4, 6),
                new Row(1, "CANNOT_FIT", 0, 6)));
    }

    @Test
    void flagOffConflictOrServerErrorIsEmpty() {
        for (HttpStatus status : new HttpStatus[]{HttpStatus.CONFLICT, HttpStatus.INTERNAL_SERVER_ERROR,
                HttpStatus.SERVICE_UNAVAILABLE}) {
            RestClient.Builder builder = RestClient.builder();
            MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
            server.expect(requestTo("http://optimize" + OptimizationSuggestClient.PATH)).andRespond(withStatus(status)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"success\": false, \"code\": \"PACKING_REVIEW3_DISABLED\"}"));

            assertThat(client(builder).suggest(Map.of("company_id", 1))).isEmpty();
        }
    }

    @Test
    void unreachableServiceIsEmpty() {
        when(tokens.getOptimizationServiceToken()).thenReturn("svc-token");
        OptimizationSuggestClient unreachable =
                new OptimizationSuggestClient(RestClient.builder().baseUrl("http://127.0.0.1:1").build(), tokens);

        assertThat(unreachable.suggest(Map.of("company_id", 1))).isEmpty();
    }

    @Test
    void uncheckedOrMalformedBodyIsEmpty() {
        OptimizationSuggestClient parser = new OptimizationSuggestClient(mock(RestClient.class), tokens);

        assertThat(parser.parse("{\"success\": true, \"data\": {\"packing_checked\": false, \"results\": []}}")).isEmpty();
        assertThat(parser.parse("{\"success\": false}")).isEmpty();
        assertThat(parser.parse("not json")).isEmpty();
        assertThat(parser.parse("{\"success\": true, \"data\": {\"packing_checked\": true, \"results\": []}}"))
                .hasValue(List.of());
    }
}
