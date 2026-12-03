package fu.se184491.loadmaster_be.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class LoadMasterDotenvTest {

    @TempDir Path temp;

    @Test void parseSkipsCommentsAndUnquotes() {
        Map<String, String> values = LoadMasterDotenv.parse("""
                # comment
                export DATABASE_URL='postgresql://db/app'
                REDIS_URL="redis://:secret@redis:6379"
                EMPTY=
                not a line
                """);
        assertEquals("postgresql://db/app", values.get("DATABASE_URL"));
        assertEquals("redis://:secret@redis:6379", values.get("REDIS_URL"));
        assertEquals("", values.get("EMPTY"));
        assertFalse(values.containsKey("not"));
    }

    @Test void jdbcUrlAcceptsLibpqAndJdbc() {
        assertEquals("jdbc:postgresql://db/app", LoadMasterDotenv.jdbcUrl("postgres://db/app"));
        assertEquals("jdbc:postgresql://db/app?sslmode=require", LoadMasterDotenv.jdbcUrl("postgresql://db/app?sslmode=require"));
        assertEquals("jdbc:postgresql://db/app", LoadMasterDotenv.jdbcUrl("jdbc:postgresql://db/app"));
        assertEquals("", LoadMasterDotenv.jdbcUrl("  "));
    }

    @Test void redisHostRedisBecomesLocalhostOutsideDocker() {
        assertEquals(
                "redis://:secret@localhost:6379",
                LoadMasterDotenv.localizeComposeRedisUrl("redis://:secret@redis:6379", false));
        assertEquals(
                "redis://:secret@redis:6379",
                LoadMasterDotenv.localizeComposeRedisUrl("redis://:secret@redis:6379", true));
    }

    @Test void findPrefersLoadMasterBeEnvOverService() throws Exception {
        Path repo = temp.resolve("LoadMaster");
        Path be = repo.resolve("LoadMaster_BE");
        Path service = be.resolve("LoadMasterService");
        Files.createDirectories(service);
        Files.writeString(be.resolve(".env"), "DATABASE_URL=jdbc:postgresql://be/db\n");
        Files.writeString(service.resolve(".env"), "DATABASE_URL=jdbc:postgresql://service/db\n");
        Path found = LoadMasterDotenv.find(service);
        assertEquals(be.resolve(".env").toAbsolutePath().normalize(), found.toAbsolutePath().normalize());
        Map<String, String> loaded = LoadMasterDotenv.load(found);
        assertEquals("jdbc:postgresql://be/db", loaded.get("DATABASE_URL"));
    }

    @Test void findFromRepoRootStillSeesBeEnv() throws Exception {
        Path repo = temp.resolve("LoadMaster");
        Path be = repo.resolve("LoadMaster_BE");
        Files.createDirectories(be);
        Files.writeString(be.resolve(".env"), "DATABASE_URL=jdbc:postgresql://be/db\n");
        Path found = LoadMasterDotenv.find(repo);
        assertEquals(be.resolve(".env").toAbsolutePath().normalize(), found.toAbsolutePath().normalize());
    }
}
