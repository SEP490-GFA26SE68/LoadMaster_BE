package fu.se184491.loadmaster_be.config;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Đọc file {@code .env} kiểu docker/compose. IntelliJ Run không nạp file này, nên backend tự tìm
 * {@code LoadMaster_BE/.env} (ưu tiên) rồi {@code LoadMasterService/.env}.
 */
final class LoadMasterDotenv {

    private static final int MAX_PARENTS = 8;
    private static final Pattern LINE = Pattern.compile("^(?:export\\s+)?([A-Za-z_][A-Za-z0-9_]*)\\s*=\\s*(.*)$");

    private LoadMasterDotenv() {
    }

    static Path find(Path start) {
        Path be = null;
        Path service = null;
        Path other = null;
        Path dir = start.toAbsolutePath().normalize();
        for (int i = 0; i < MAX_PARENTS && dir != null; i++) {
            for (Path candidate : candidatesIn(dir)) {
                if (!Files.isRegularFile(candidate)) {
                    continue;
                }
                Path parent = candidate.getParent();
                String folder = parent == null || parent.getFileName() == null ? "" : parent.getFileName().toString();
                if ("LoadMaster_BE".equals(folder) && be == null) {
                    be = candidate;
                } else if ("LoadMasterService".equals(folder) && service == null) {
                    service = candidate;
                } else if (other == null) {
                    other = candidate;
                }
            }
            dir = dir.getParent();
        }
        if (be != null) {
            return be;
        }
        if (service != null) {
            return service;
        }
        return other;
    }

    static Map<String, String> parse(String text) {
        Map<String, String> values = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) {
            return values;
        }
        if (text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.isEmpty() || line.startsWith("#")) {
                continue;
            }
            Matcher matcher = LINE.matcher(line);
            if (!matcher.matches()) {
                continue;
            }
            values.put(matcher.group(1), unquote(matcher.group(2).strip()));
        }
        return values;
    }

    static Map<String, String> load(Path file) throws IOException {
        Map<String, String> values = parse(Files.readString(file, StandardCharsets.UTF_8));
        String databaseUrl = values.get("DATABASE_URL");
        if (databaseUrl != null) {
            values.put("DATABASE_URL", jdbcUrl(databaseUrl));
        }
        String redisUrl = values.get("REDIS_URL");
        if (redisUrl != null) {
            values.put("REDIS_URL", localizeComposeRedisUrl(redisUrl, runningInsideDocker()));
        }
        return values;
    }

    /** {@code postgres://} / {@code postgresql://} (URI libpq) thành JDBC. */
    static String jdbcUrl(String raw) {
        String url = raw == null ? "" : raw.strip();
        if (url.isEmpty()) {
            return url;
        }
        String lower = url.toLowerCase(Locale.ROOT);
        if (lower.startsWith("postgres://")) {
            return "jdbc:postgresql://" + url.substring("postgres://".length());
        }
        if (lower.startsWith("postgresql://")) {
            return "jdbc:postgresql://" + url.substring("postgresql://".length());
        }
        return url;
    }

    /**
     * Compose đặt host Redis là tên service {@code redis}. JVM trên máy host (IntelliJ) không resolve tên đó:
     * đổi thành {@code localhost} khi không chạy trong container.
     */
    static String localizeComposeRedisUrl(String raw, boolean insideDocker) {
        if (insideDocker || raw == null || raw.isBlank()) {
            return raw;
        }
        return raw.replace("@redis:", "@localhost:").replace("://redis:", "://localhost:");
    }

    static boolean runningInsideDocker() {
        return Files.exists(Path.of("/.dockerenv"));
    }

    private static Path[] candidatesIn(Path dir) {
        return new Path[] {
                dir.resolve(".env"),
                dir.resolve("LoadMaster_BE").resolve(".env"),
                dir.resolve("LoadMasterService").resolve(".env"),
                dir.resolve("LoadMaster_BE").resolve("LoadMasterService").resolve(".env")
        };
    }

    private static String unquote(String value) {
        if (value.length() >= 2) {
            char first = value.charAt(0);
            char last = value.charAt(value.length() - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return value.substring(1, value.length() - 1);
            }
        }
        return value;
    }
}
