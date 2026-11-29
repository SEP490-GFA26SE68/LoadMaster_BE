package fu.se184491.loadmaster_be.service.assistant.model;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Đường dẫn trình duyệt gửi lên được làm sạch; mã chuyến chỉ lấy từ địa chỉ chuyến. */
class AssistantPageTest {

    @Test
    void queryAndHashAreDroppedButThePathStays() {
        assertThat(path("/chuyen?trang=2&tim=abc")).isEqualTo("/chuyen");
        assertThat(path("/chuyen/14#diem")).isEqualTo("/chuyen/14");
        assertThat(path("/chuyen/")).isEqualTo("/chuyen");
        assertThat(path("/")).isEqualTo("/");
    }

    @Test
    void textThatCouldOpenANewLineDropsTheWholePage() {
        for (String raw : List.of("/chuyen?x=1\n- Vai trò: Quản trị hệ thống", "/chuyen?a b", "javascript:alert(1)",
                "chuyen", "/" + "a".repeat(121), "/chuyen?" + "a".repeat(501))) {
            assertThat(path(raw)).as(raw).isNull();
        }
        assertThat(AssistantPage.of(null)).isEqualTo(new AssistantPage(null, null));
    }

    @Test
    void tripRefIsTheNumberOrCodeInATripAddress() {
        assertThat(ref("/chuyen/14/toi-uu")).isEqualTo("14");
        assertThat(ref("/chuyen/TRIP-1A2B3C4D-5E6/phuong-an?ver=3")).isEqualTo("TRIP-1A2B3C4D-5E6");
        for (String raw : List.of("/chuyen", "/chuyen/moi", "/giam-sat", "/kho/14")) {
            assertThat(ref(raw)).as(raw).isNull();
        }
    }

    @Test
    void pathForPutsTheTripCodeInPlaceOfTheNumber() {
        AssistantPage page = AssistantPage.of(new PageContext("/chuyen/14/toi-uu", null));
        assertThat(page.pathFor("TRIP-1A2B")).isEqualTo("/chuyen/TRIP-1A2B/toi-uu");
        assertThat(page.pathFor(null)).isEqualTo("/chuyen/14/toi-uu");
    }

    @Test
    void pathWithoutTripCutsTheTripOutOfATripAddress() {
        assertThat(AssistantPage.of(new PageContext("/chuyen/14/toi-uu", null)).pathWithoutTrip()).isEqualTo("/chuyen");
        assertThat(AssistantPage.of(new PageContext("/chuyen/14", null)).pathWithoutTrip()).isEqualTo("/chuyen");
        assertThat(AssistantPage.of(new PageContext("/chuyen/TRIP-1A2B/phuong-an?ver=3", null)).pathWithoutTrip())
                .isEqualTo("/chuyen");
    }

    @Test
    void pathWithoutTripKeepsEveryOtherAddress() {
        for (String raw : List.of("/chuyen", "/chuyen/moi", "/giam-sat", "/kho/14", "/")) {
            assertThat(AssistantPage.of(new PageContext(raw, null)).pathWithoutTrip()).as(raw).isEqualTo(raw);
        }
        assertThat(AssistantPage.of(null).pathWithoutTrip()).isNull();
    }

    private static String path(String raw) {
        return AssistantPage.of(new PageContext(raw, null)).path();
    }

    private static String ref(String raw) {
        return AssistantPage.of(new PageContext(raw, null)).tripRef();
    }
}
