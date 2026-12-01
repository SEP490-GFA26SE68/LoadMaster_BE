package fu.se184491.loadmaster_be.service.assistant.support;

import fu.se184491.loadmaster_be.entity.trip.Trip;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import fu.se184491.loadmaster_be.helpers.CurrentUserService;
import fu.se184491.loadmaster_be.service.assistant.tool.action.LinkTool;
import fu.se184491.loadmaster_be.service.assistant.tool.action.OpenPageTool;
import fu.se184491.loadmaster_be.service.monitoring.TripLookupHelper;

import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * {@link LinkTool} và {@link OpenPageTool} thật trên bộ tra chuyến giả: người hỏi thuộc công ty {@link #COMPANY}, và chỉ
 * các mã chuyến được kể mới tra ra (mã khác, hay của công ty khác, ném {@code TRIP_NOT_FOUND} như bộ tra thật).
 */
public final class LinkTools {

    public static final long COMPANY = 1L;

    private LinkTools() {
    }

    /** Công cụ gắn liên kết mà công ty {@link #COMPANY} có đúng các chuyến mang những mã này. */
    public static LinkTool linkTool(String... knownTripCodes) {
        CurrentUserService currentUser = mock(CurrentUserService.class);
        when(currentUser.getCurrentCompanyId()).thenReturn(COMPANY);
        TripLookupHelper trips = mock(TripLookupHelper.class);
        when(trips.requireTrip(anyString(), anyLong())).thenThrow(new AppException(ErrorCode.TRIP_NOT_FOUND));
        for (String code : knownTripCodes) {
            doReturn(Trip.builder().tripCode(code).build()).when(trips).requireTrip(code, COMPANY);
        }
        return new LinkTool(currentUser, trips);
    }

    /** Công cụ mở màn dùng chung bộ dựng liên kết với một {@link #linkTool} mới (cùng các chuyến đã kể). */
    public static OpenPageTool openPageTool(String... knownTripCodes) {
        return new OpenPageTool(linkTool(knownTripCodes));
    }
}
