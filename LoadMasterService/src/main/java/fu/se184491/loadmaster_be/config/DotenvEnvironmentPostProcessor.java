package fu.se184491.loadmaster_be.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.PropertySource;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * Nạp {@code LoadMaster_BE/.env} trước khi Spring gắn DataSource. IntelliJ Run không đọc file dotenv,
 * nên {@code ${DATABASE_URL}} thành chuỗi không bắt đầu bằng {@code jdbc} và Hikari từ chối.
 * Không ghi đè cấu hình test (classpath {@code config/application.yml}).
 */
public final class DotenvEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String PROPERTY_SOURCE_NAME = "loadmasterDotenv";
    private static final Logger log = LoggerFactory.getLogger(DotenvEnvironmentPostProcessor.class);

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        if (environment.getPropertySources().contains(PROPERTY_SOURCE_NAME)
                || skipForTests()
                || hasTestPropertySource(environment)) {
            return;
        }
        Path file = LoadMasterDotenv.find(Path.of(System.getProperty("user.dir", ".")));
        if (file == null) {
            log.warn("Khong tim thay .env (LoadMaster_BE/.env hoac LoadMasterService/.env). DATABASE_URL phai la jdbc.");
            return;
        }
        try {
            Map<String, Object> values = new HashMap<>();
            values.putAll(LoadMasterDotenv.load(file));
            environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, values));
            log.info("Da nap {} bien tu {}", values.size(), file.toAbsolutePath().normalize());
        } catch (Exception ex) {
            throw new IllegalStateException("Khong doc duoc " + file.toAbsolutePath().normalize(), ex);
        }
    }

    static boolean skipForTests() {
        return DotenvEnvironmentPostProcessor.class.getClassLoader().getResource("config/application.yml") != null;
    }

    static boolean hasTestPropertySource(ConfigurableEnvironment environment) {
        for (PropertySource<?> source : environment.getPropertySources()) {
            String name = source.getName();
            if (name.contains("Inlined Test") || name.contains("Test PropertySource")) {
                return true;
            }
        }
        for (String profile : environment.getActiveProfiles()) {
            if ("test".equalsIgnoreCase(profile)) {
                return true;
            }
        }
        return false;
    }
}
