package fu.se184491.loadmaster_be.service.assistant;

import fu.se184491.loadmaster_be.constant.account.UserRole;
import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantCaller;
import fu.se184491.loadmaster_be.service.assistant.model.AssistantPage;
import fu.se184491.loadmaster_be.service.assistant.model.PageContext;
import fu.se184491.loadmaster_be.service.assistant.model.ViewerContext;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** "Chuyến này" chỉ tra trong công ty của người hỏi, và chỉ cho vai trò xem được chuyến. */
class CurrentTripResolverTest {

    private static final AssistantCaller DISPATCHER =
            new AssistantCaller(8L, 1L, UserRole.DISPATCHER, "Vận tải Long Bình", "Pro");

    private final TripLookupHelper lookup = mock(TripLookupHelper.class);
    private final CurrentTripResolver resolver = new CurrentTripResolver(lookup);

    @Test
    void numberInTheAddressBecomesTheTripCodeOfTheCallersCompany() {
        when(lookup.requireTrip("14", 1L)).thenReturn(trip("TRIP-1A2B3C4D-5E6"));

        assertThat(resolver.tripCode(DISPATCHER, page("/chuyen/14/toi-uu"), null))
                .contains("TRIP-1A2B3C4D-5E6");
    }

    @Test
    void tripOfAnotherCompanyIsNotResolved() {
        when(lookup.requireTrip("99", 1L)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));

        assertThat(resolver.tripCode(DISPATCHER, page("/chuyen/99"), null)).isEmpty();
    }

    @Test
    void viewerTripIsUsedWhenTheAddressHasNoTrip() {
        when(lookup.requireTrip("TRIP-2026-1101", 1L)).thenReturn(trip("TRIP-2026-1101"));

        assertThat(resolver.tripCode(DISPATCHER, page("/giam-sat"), new ViewerContext("TRIP-2026-1101", null, null)))
                .contains("TRIP-2026-1101");
        verify(lookup).requireTrip("TRIP-2026-1101", 1L);
    }

    @Test
    void guestsDriversAndPlatformRolesNeverLookUp() {
        AssistantPage trip = page("/chuyen/14");

        assertThat(resolver.tripCode(null, trip, null)).isEmpty();
        for (UserRole role : new UserRole[] {UserRole.DRIVER, UserRole.WAREHOUSE_WORKER, UserRole.SYSTEM_ADMIN}) {
            assertThat(resolver.tripCode(new AssistantCaller(8L, 1L, role, null, null), trip, null))
                    .as(role.name()).isEmpty();
        }
        assertThat(resolver.tripCode(new AssistantCaller(8L, null, UserRole.DISPATCHER, null, null), trip, null))
                .isEmpty();

        verifyNoInteractions(lookup);
    }

    @Test
    void nothingToLookUpMeansNoQuery() {
        assertThat(resolver.tripCode(DISPATCHER, page("/chuyen"), null)).isEmpty();
        assertThat(resolver.tripCode(DISPATCHER, page("/chuyen"), new ViewerContext(null, "42", null))).isEmpty();

        verifyNoInteractions(lookup);
    }

    /** Mã chuyến khung 3D gửi kèm là chữ trình duyệt: sai dạng mã TRIP-… thì bị bỏ, không tra cơ sở dữ liệu. */
    @Test
    void viewerTripOfTheWrongShapeIsIgnoredWithoutAQuery() {
        for (String wrong : new String[] {"TRIP-2026\u0000-1101", "42", "trip-2026-1101", "TRIP-", "TRIP-2026 1101",
                "../chuyen/9", "TRIP-" + "A".repeat(41), "TRIP-2026-1101\n"}) {
            assertThat(resolver.tripCode(DISPATCHER, page("/giam-sat"), new ViewerContext(wrong, null, null)))
                    .as(wrong).isEmpty();
        }

        verifyNoInteractions(lookup);
    }

    /** Dạng hợp lệ nhưng không phải chuyến của công ty: vẫn là một lần tra và kết quả rỗng. */
    @Test
    void viewerTripOfTheRightShapeIsStillLookedUpInTheCallersCompany() {
        when(lookup.requireTrip("TRIP-2026-9999", 1L)).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));

        assertThat(resolver.tripCode(DISPATCHER, page("/giam-sat"), new ViewerContext("TRIP-2026-9999", null, null)))
                .isEmpty();
        verify(lookup).requireTrip("TRIP-2026-9999", 1L);
    }

    private static AssistantPage page(String path) {
        return AssistantPage.of(new PageContext(path, null));
    }

    private static Trip trip(String code) {
        return Trip.builder().tripCode(code).build();
    }
}
