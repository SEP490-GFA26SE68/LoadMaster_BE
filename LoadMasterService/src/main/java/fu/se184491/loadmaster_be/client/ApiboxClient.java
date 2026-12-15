package fu.se184491.loadmaster_be.client;

import fu.se184491.loadmaster_be.constant.company.Region;
import fu.se184491.loadmaster_be.dto.response.company.WarehouseRegionResponse;
import fu.se184491.loadmaster_be.entity.payroll.MinimumWage;
import fu.se184491.loadmaster_be.exception.AppException;
import fu.se184491.loadmaster_be.exception.ErrorCode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.math.BigDecimal;
import java.net.URI;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
@Slf4j
public class ApiboxClient {

    private final RestTemplate restTemplate;
    private final String baseUrl;
    private final String apiKey;

    // A preview and its subsequent save use the same server-verified public location data.
    private record Point(BigDecimal latitude, BigDecimal longitude, String date) {}
    private record CachedWage(WarehouseRegionResponse wage, Instant expiresAt) {}
    private final Map<Point, CachedWage> recent = Collections.synchronizedMap(
            new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<Point, CachedWage> eldest) {
                    return size() > 256;
                }
            });

    @Autowired
    public ApiboxClient(
            @Value("${app.apibox.base-url:https://apibox.io.vn}") String baseUrl,
            @Value("${app.apibox.api-key:}") String apiKey
    ) {
        this(httpClient(), baseUrl, apiKey);
    }

    private static RestTemplate httpClient() {
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(3000);
        factory.setReadTimeout(5000);
        return new RestTemplate(factory);
    }

    ApiboxClient(RestTemplate restTemplate, String baseUrl, String apiKey) {
        this.restTemplate = restTemplate;
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
    }

    public WarehouseRegionResponse lookupWageAt(BigDecimal latitude, BigDecimal longitude, String date) {
        var point = new Point(latitude.stripTrailingZeros(), longitude.stripTrailingZeros(), date);
        var cached = recent.get(point);
        if (cached != null && Instant.now().isBefore(cached.expiresAt())) return cached.wage();

        var uri = UriComponentsBuilder.fromUriString(baseUrl)
                .pathSegment("v1", "vn-geo")
                .queryParam("lat", point.latitude().toPlainString())
                .queryParam("lng", point.longitude().toPlainString())
                .queryParam("max_distance", 0);
        var geo = get(uri, GeoResult.class);
        if (geo == null || !geo.found() || !geo.inside() || geo.province() == null || geo.ward() == null
                || geo.province().code() == null || !geo.province().code().matches("[0-9]{2}")
                || geo.ward().code() == null || !geo.ward().code().matches("[0-9]{5}")) {
            throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED, "Không xác định được địa bàn chứa vị trí kho");
        }
        var wage = lookupWage(geo.province().code(), geo.ward().code(), date);
        String locality = geo.ward().label() != null && geo.province().label() != null
                ? geo.ward().label() + ", " + geo.province().label() : null;
        var result = new WarehouseRegionResponse(wage.region(), wage.monthly(), wage.effectiveFrom(), locality);
        recent.put(point, new CachedWage(result, Instant.now().plusSeconds(300)));
        return result;
    }

    public Region lookupRegion(String province, String ward, String date) {
        return lookup(province, ward, date).region();
    }

    public WarehouseRegionResponse lookupWage(String province, String ward, String date) {
        var result = lookup(province, ward, date);
        if (result.monthly() <= 0 || result.effectiveFrom() == null || result.effectiveFrom().isBlank()) {
            throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED, "Thiếu mức lương hoặc ngày hiệu lực");
        }
        return result;
    }

    private WarehouseRegionResponse lookup(String province, String ward, String date) {
        if (province == null || province.isBlank() || ward == null || ward.isBlank()) {
            throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED, "Thiếu tỉnh/thành hoặc xã/phường");
        }

        try {
            var builder = UriComponentsBuilder.fromUriString(baseUrl)
                    .pathSegment("v1", "vn-min-wage")
                    .queryParam("province", province.trim())
                    .queryParam("ward", ward.trim());
            if (date != null && !date.isBlank()) builder.queryParam("date", date.trim());
            var payload = get(builder, ApiboxRegionResponse.class);
            if (payload == null || (payload.results() != null && payload.results().size() != 1)) {
                throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED, "Cần đúng một kết quả xã/phường");
            }
            if (payload.date() != null && date != null && !payload.date().equals(date.trim())) {
                throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED, "Ngày tra cứu không khớp");
            }
            var result = payload.results() == null
                    ? new WardResult(payload.region(), payload.monthly()) : payload.results().getFirst();
            String region = result.region();
            if (region == null || region.isBlank()) {
                throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED, "APIBox không trả về vùng hợp lệ");
            }
            return new WarehouseRegionResponse(Region.valueOf(region.trim().toUpperCase(Locale.ROOT)),
                    result.monthly() == null ? 0 : result.monthly(), payload.effective_from(), null);
        } catch (AppException ex) {
            throw ex;
        } catch (Exception ex) {
            log.warn("APIBox lookup failed: {}", ex.getClass().getSimpleName());
            throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED);
        }
    }

    private <T> T get(UriComponentsBuilder builder, Class<T> type) {
        if (apiKey == null || apiKey.isBlank()) {
            throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED, "Thiếu APIBOX_API_KEY");
        }
        URI uri = builder.build().encode().toUri();
        if ("apibox.vn".equalsIgnoreCase(uri.getHost())) {
            throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED, "Cần cập nhật APIBOX_BASE_URL sang https://apibox.io.vn");
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(apiKey);
        try {
            return restTemplate.exchange(uri, HttpMethod.GET, new HttpEntity<Void>(headers), type).getBody();
        } catch (RestClientException ex) {
            if (type == NationalRates.class) {
                if (ex instanceof RestClientResponseException response) {
                    int status = response.getStatusCode().value();
                    String reason = switch (status) {
                        case 401, 403 -> "AUTH";
                        case 429 -> "LIMIT";
                        default -> "HTTP";
                    };
                    throw syncFailure(reason, "HTTP " + status);
                }
                throw syncFailure(ex instanceof ResourceAccessException ? "NETWORK" : "DATA", ex.getClass().getSimpleName());
            }
            log.warn("APIBox {} failed: {}", type.getSimpleName(), ex.getClass().getSimpleName());
            throw new AppException(ErrorCode.APIBOX_LOOKUP_FAILED);
        }
    }

    private static AppException syncFailure(String reason, String detail) {
        log.warn("APIBox NationalRates failed: {} ({})", reason, detail);
        return new AppException(ErrorCode.APIBOX_LOOKUP_FAILED, Map.of("reason", reason));
    }

    private record Schedule(String decree, LocalDate effective_from, Map<String, Integer> monthly,
                            Map<String, Integer> hourly) {
        void appendTo(List<MinimumWage> rows) {
            if (decree == null || decree.isBlank() || decree.length() > 100 || effective_from == null
                    || monthly == null || hourly == null)
                throw syncFailure("DATA", "missing decree, effective_from, monthly or hourly");
            for (Region region : Region.values()) {
                Integer salary = monthly.get(region.name());
                Integer hour = hourly.get(region.name());
                if (salary == null || salary <= 0 || hour == null || hour <= 0)
                    throw syncFailure("DATA", "invalid monthly or hourly for region " + region);
                rows.add(new MinimumWage(region, effective_from, salary, hour, decree));
            }
        }
    }

    private record RegionWage(String region, Integer monthly, Integer hourly) {}

    private record NationalRates(LocalDate date, String decree, LocalDate effective_from, LocalDate effective_to,
                                 List<RegionWage> rates, Map<String, Integer> monthly, Map<String, Integer> hourly,
                                 Schedule upcoming) {
        Schedule current() {
            if (rates == null) return new Schedule(decree, effective_from, monthly, hourly);
            if (rates.size() != Region.values().length) {
                throw syncFailure("DATA", "unexpected number of regions");
            }
            var months = new LinkedHashMap<String, Integer>();
            var hours = new LinkedHashMap<String, Integer>();
            for (var rate : rates) {
                if (rate == null || rate.region() == null || months.containsKey(rate.region())) {
                    throw syncFailure("DATA", "missing or duplicate region");
                }
                months.put(rate.region(), rate.monthly());
                hours.put(rate.region(), rate.hourly());
            }
            return new Schedule(decree, effective_from, months, hours);
        }
    }

    public List<MinimumWage> minimumWages(LocalDate day) {
        var payload = get(UriComponentsBuilder.fromUriString(baseUrl).pathSegment("v1", "vn-min-wage")
                .queryParam("date", day), NationalRates.class);
        if (payload == null || !day.equals(payload.date()) || payload.effective_from() == null
                || payload.effective_from().isAfter(day)
                || (payload.effective_to() != null && payload.effective_to().isBefore(day))) {
            throw syncFailure("DATE", "missing or inconsistent effective dates for " + day);
        }
        var rows = new ArrayList<MinimumWage>();
        payload.current().appendTo(rows);
        var next = payload.upcoming();
        if (next != null) {
            if (next.effective_from() == null || !next.effective_from().isAfter(day))
                throw syncFailure("DATE", "invalid upcoming effective_from");
            next.appendTo(rows);
        }
        return rows;
    }

    private record GeoUnit(String code, String full_name, String name) {
        String label() {
            return full_name == null || full_name.isBlank() ? name : full_name;
        }
    }
    private record GeoResult(boolean found, boolean inside, GeoUnit province, GeoUnit ward) {}
    private record WardResult(String region, Integer monthly) {}
    private record ApiboxRegionResponse(String date, String effective_from, String region,
                                        Integer monthly, List<WardResult> results) {
    }
}
