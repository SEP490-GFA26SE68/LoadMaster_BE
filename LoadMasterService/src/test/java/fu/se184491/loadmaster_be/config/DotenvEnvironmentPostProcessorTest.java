package fu.se184491.loadmaster_be.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.mock.env.MockEnvironment;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** Khong khoi Spring context, DataSource hay file .env that (co secret). */
class DotenvEnvironmentPostProcessorTest {

    @Test void skipWhenTestClasspathConfigIsPresent() {
        assertTrue(DotenvEnvironmentPostProcessor.skipForTests());
    }

    @Test void skipWhenInlinedTestPropertiesExist() {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource("Inlined Test Properties", Map.of(
                "spring.datasource.url", "jdbc:h2:mem:x")));
        assertTrue(DotenvEnvironmentPostProcessor.hasTestPropertySource(environment));
    }

    @Test void skipWhenTestProfileActive() {
        var environment = new MockEnvironment();
        environment.setActiveProfiles("test");
        assertTrue(DotenvEnvironmentPostProcessor.hasTestPropertySource(environment));
    }

    @Test void postProcessorDoesNotReplaceExistingSource() {
        var environment = new StandardEnvironment();
        environment.getPropertySources().addFirst(new MapPropertySource(
                DotenvEnvironmentPostProcessor.PROPERTY_SOURCE_NAME,
                Map.of("DATABASE_URL", "jdbc:postgresql://already/set")));
        new DotenvEnvironmentPostProcessor().postProcessEnvironment(environment, new SpringApplication());
        assertEquals(
                "jdbc:postgresql://already/set",
                environment.getProperty("DATABASE_URL"));
    }

    @Test void runsAfterConfigDataSoYamlIsAlreadyLoaded() {
        assertTrue(new DotenvEnvironmentPostProcessor().getOrder() > ConfigDataEnvironmentPostProcessor.ORDER);
    }

    @Test void dotenvDoesNotOverrideSystemEnvironment() {
        var environment = new StandardEnvironment();
        environment.getPropertySources().replace(
                StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                new MapPropertySource(
                        StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                        Map.of("DATABASE_URL", "jdbc:postgresql://from-os/db")));
        DotenvEnvironmentPostProcessor.addDotenvSource(environment, Map.of(
                "DATABASE_URL", "jdbc:postgresql://from-file/db",
                "ONLY_IN_FILE", "yes"));
        assertEquals("jdbc:postgresql://from-os/db", environment.getProperty("DATABASE_URL"));
        assertEquals("yes", environment.getProperty("ONLY_IN_FILE"));
    }
}
