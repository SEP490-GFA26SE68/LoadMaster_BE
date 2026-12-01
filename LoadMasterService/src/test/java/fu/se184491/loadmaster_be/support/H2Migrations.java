package fu.se184491.loadmaster_be.support;

import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** H2 chạy đúng file migration của app; phần chỉ PostgreSQL (RLS, REVOKE, DO) nằm sau một dòng đánh dấu và bị bỏ. */
public final class H2Migrations {

    private static final String POSTGRES_ONLY = "-- ==== Chỉ PostgreSQL";

    private H2Migrations() {
    }

    public static DataSource database(String name) {
        return new DriverManagerDataSource("jdbc:h2:mem:" + name + "-" + UUID.randomUUID()
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
    }

    public static void run(DataSource database, String file) {
        try {
            String script = new ClassPathResource("db/migration/" + file).getContentAsString(StandardCharsets.UTF_8);
            int cut = script.indexOf(POSTGRES_ONLY);
            String common = cut < 0 ? script : script.substring(0, cut);
            ResourceDatabasePopulator populator =
                    new ResourceDatabasePopulator(new ByteArrayResource(common.getBytes(StandardCharsets.UTF_8)));
            populator.setSqlScriptEncoding("UTF-8");
            populator.execute(database);
        } catch (IOException failure) {
            throw new UncheckedIOException(failure);
        }
    }
}
