package fu.se184491.loadmaster_be.client;

import fu.se184491.loadmaster_be.client.ExpoPushClient.Message;
import fu.se184491.loadmaster_be.client.ExpoPushClient.Ticket;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class ExpoPushClientTest {

    private static final String SEND = "https://expo.test/--/api/v2/push/send";

    private RestClient.Builder builder;
    private MockRestServiceServer server;

    @BeforeEach
    void setUp() {
        builder = RestClient.builder().baseUrl("https://expo.test");
        server = MockRestServiceServer.bindTo(builder).build();
    }

    private static Message message(String token) {
        return new Message(token, "Kho đã xếp xong", "Chuyến TRIP-0007", Map.of("notificationId", 12L));
    }

    @Test
    void sendsTheMessagesAndReadsTheTicketsInOrder() {
        server.expect(once(), requestTo(SEND)).andExpect(method(HttpMethod.POST))
                .andExpect(headerDoesNotExist("Authorization"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$[0].to").value("A"))
                .andExpect(jsonPath("$[0].title").value("Kho đã xếp xong"))
                .andExpect(jsonPath("$[0].body").value("Chuyến TRIP-0007"))
                .andExpect(jsonPath("$[0].sound").value("default"))
                .andExpect(jsonPath("$[0].priority").value("high"))
                .andExpect(jsonPath("$[0].channelId").value("default"))
                .andExpect(jsonPath("$[0].data.notificationId").value(12))
                .andExpect(jsonPath("$[1].to").value("B"))
                .andRespond(withSuccess("""
                        {"data":[{"status":"ok","id":"r-1"},
                                 {"status":"error","message":"not registered","details":{"error":"DeviceNotRegistered"}}]}
                        """, MediaType.APPLICATION_JSON));

        List<Ticket> tickets = new ExpoPushClient(builder.build(), "").send(List.of(message("A"), message("B")));

        assertThat(tickets).containsExactly(new Ticket("A", "r-1", null), new Ticket("B", null, "DeviceNotRegistered"));
        server.verify();
    }

    @Test
    void sendsAtMostOneHundredPerRequest() {
        server.expect(once(), requestTo(SEND)).andExpect(jsonPath("$.length()").value(100))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo(SEND)).andExpect(jsonPath("$.length()").value(20))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));

        new ExpoPushClient(builder.build(), "").send(IntStream.range(0, 120).mapToObj(i -> message("T" + i)).toList());

        server.verify();
    }

    @Test
    void theAccessTokenGoesInTheHeaderWhenTheProjectHasOne() {
        server.expect(once(), requestTo(SEND)).andExpect(header("Authorization", "Bearer secret"))
                .andRespond(withSuccess("{\"data\":[]}", MediaType.APPLICATION_JSON));

        new ExpoPushClient(builder.build(), "secret").send(List.of(message("A")));

        server.verify();
    }

    @Test
    void aFailedRequestLosesThatBatchButNeverThrows() {
        server.expect(once(), requestTo(SEND)).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
        server.expect(once(), requestTo(SEND))
                .andRespond(withSuccess("{\"data\":[{\"status\":\"ok\",\"id\":\"r-9\"}]}", MediaType.APPLICATION_JSON));

        List<Ticket> tickets = new ExpoPushClient(builder.build(), "")
                .send(IntStream.range(0, 101).mapToObj(i -> message("T" + i)).toList());

        assertThat(tickets).containsExactly(new Ticket("T100", "r-9", null));
    }

    @Test
    void receiptsSayWhichPhonesAreGone() {
        server.expect(once(), requestTo("https://expo.test/--/api/v2/push/getReceipts"))
                .andExpect(jsonPath("$.ids[0]").value("r-1"))
                .andRespond(withSuccess("""
                        {"data":{"r-1":{"status":"ok"},
                                 "r-2":{"status":"error","details":{"error":"DeviceNotRegistered"}}}}
                        """, MediaType.APPLICATION_JSON));

        assertThat(new ExpoPushClient(builder.build(), "").failures(List.of("r-1", "r-2")))
                .isEqualTo(Map.of("r-2", "DeviceNotRegistered"));
    }

    @Test
    void unreadableReceiptsCountAsNoFailure() {
        server.expect(once(), requestTo("https://expo.test/--/api/v2/push/getReceipts"))
                .andRespond(withStatus(HttpStatus.BAD_GATEWAY));

        assertThat(new ExpoPushClient(builder.build(), "").failures(List.of("r-1"))).isEmpty();
    }
}
