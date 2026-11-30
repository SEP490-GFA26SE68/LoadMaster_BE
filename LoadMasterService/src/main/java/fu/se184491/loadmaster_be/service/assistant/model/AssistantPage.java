package fu.se184491.loadmaster_be.service.assistant.model;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Màn đang mở sau khi làm sạch. Trình duyệt gửi {@code pathname + search}: tham số sau {@code ?} hay {@code #} bị bỏ,
 * còn đường dẫn thì giữ. Chữ có thể mở dòng mới trong prompt (xuống dòng, khoảng trắng, quá dài) làm cả màn bị bỏ.
 * {@code path} là {@code null} khi sai dạng; {@code tripRef} là số hay mã chuyến trong địa chỉ {@code /chuyen/…}, hoặc
 * {@code null}.
 */
public record AssistantPage(String path, String tripRef) {

    private static final Pattern RAW = Pattern.compile("^(/[A-Za-z0-9/_-]{0,120})(?:[?#][^\\s\\p{Cntrl}]{0,500})?$");
    private static final Pattern TRIP_REF = Pattern.compile("^/chuyen/([0-9]{1,19}|TRIP-[A-Z0-9-]{1,40})(?:/.*)?$");

    /** Không bao giờ trả {@code null}. */
    public static AssistantPage of(PageContext page) {
        if (page == null || page.path() == null) {
            return new AssistantPage(null, null);
        }
        Matcher raw = RAW.matcher(page.path());
        if (!raw.matches()) {
            return new AssistantPage(null, null);
        }
        String path = raw.group(1);
        if (path.length() > 1 && path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        Matcher trip = TRIP_REF.matcher(path);
        return new AssistantPage(path, trip.matches() ? trip.group(1) : null);
    }

    /** Đường dẫn với mã chuyến thay cho số trong địa chỉ; giữ nguyên khi không có mã hay không phải địa chỉ chuyến. */
    public String pathFor(String tripCode) {
        if (path == null || tripRef == null || tripCode == null || tripCode.isBlank()) {
            return path;
        }
        Matcher trip = TRIP_REF.matcher(path);
        if (!trip.matches()) {
            return path;
        }
        return path.substring(0, trip.start(1)) + tripCode + path.substring(trip.end(1));
    }

    /**
     * Đường dẫn khi không tra được chuyến: địa chỉ chuyến bị cắt tới {@code /chuyen} (bỏ số hay mã chuyến và phần theo
     * sau), địa chỉ khác giữ nguyên. Để số trình duyệt gửi không vào prompt khi nó không phải chuyến của công ty.
     */
    public String pathWithoutTrip() {
        if (path == null || tripRef == null) {
            return path;
        }
        Matcher trip = TRIP_REF.matcher(path);
        return trip.matches() ? path.substring(0, trip.start(1) - 1) : path;
    }
}
