package fu.se184491.loadmaster_be.repository.cargo;

import org.junit.jupiter.api.*;
import org.springframework.context.annotation.*;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.*;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import jakarta.persistence.EntityManagerFactory;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Số kiện dùng để chọn giới hạn thời gian tối ưu phải khớp số kiện OptimizeService đọc: kiện của yêu cầu giao thuộc
 * chuyến, nối với điểm giao của chính yêu cầu đó trên chuyến (async_optimization_runner). Container riêng, không Boot.
 */
class PackagesSentToOptimizerCountPostgresTest {
    static PostgreSQLContainer postgres;
    static AnnotationConfigApplicationContext context;
    static JdbcTemplate sql;
    static CargoPackageRepository packages;

    @Configuration
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackages = "fu.se184491.loadmaster_be.repository",
            excludeFilters = @ComponentScan.Filter(type = FilterType.REGEX,
                    pattern = "^(?!.*(?:CargoPackageRepository)$).*$"))
    static class Config {
        @Bean DataSource dataSource() {
            var uri = java.net.URI.create(postgres.getJdbcUrl().substring(5));
            if (!"/optimizer_count_test".equals(uri.getPath()) || uri.getPort() == 5432
                    || uri.getPort() != postgres.getMappedPort(5432)
                    || !Set.of("localhost", "127.0.0.1").contains(uri.getHost()))
                throw new IllegalStateException("Disposable local container only");
            return new DriverManagerDataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
        }
        @Bean LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource ds,
                org.springframework.beans.factory.config.ConfigurableListableBeanFactory beans) {
            var f = new LocalContainerEntityManagerFactoryBean();
            f.setDataSource(ds);
            f.setPackagesToScan("fu.se184491.loadmaster_be.entity");
            f.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            f.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "create", "jakarta.persistence.validation.mode", "none",
                    "hibernate.resource.beans.container", new org.springframework.orm.jpa.hibernate.SpringBeanContainer(beans)));
            return f;
        }
        @Bean fu.se184491.loadmaster_be.service.qr.AesQrTokenService qr() {
            return org.mockito.Mockito.mock(fu.se184491.loadmaster_be.service.qr.AesQrTokenService.class);
        }
        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory f) { return new JpaTransactionManager(f); }
    }

    @BeforeAll static void start() {
        postgres = new PostgreSQLContainer("postgres:17-alpine").withDatabaseName("optimizer_count_test");
        postgres.start();
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().remove("systemEnvironment");
        context.getEnvironment().getPropertySources().remove("systemProperties");
        context.register(Config.class);
        context.refresh();
        sql = new JdbcTemplate(context.getBean(DataSource.class));
        packages = context.getBean(CargoPackageRepository.class);
    }

    @AfterAll static void stop() {
        if (context != null) context.close();
        if (postgres != null) postgres.stop();
    }

    @BeforeEach void fixtures() {
        sql.execute("TRUNCATE companies RESTART IDENTITY CASCADE");
        sql.update("INSERT INTO companies(id,company_code,company_name,tax_code,billing_email,status) VALUES(1,'C1','Fixture','T1','one@example.test','ACTIVE')");
        String stamp = "2026-11-11 00:00:00";
        sql.update("INSERT INTO users(id,company_id,keycloak_id,email,full_name,user_role_type,status,created_at,updated_at) VALUES(8,1,'fixture','fixture@example.test','Fixture','DISPATCHER','ACTIVE',CAST(? AS timestamp),CAST(? AS timestamp))", stamp, stamp);
        sql.update("INSERT INTO vehicle_types(id,company_id,name,inner_length,inner_width,inner_height,max_payload_kg,max_cog_offset_ratio,hazardous_capable) VALUES(1,1,'Fixture',400,200,200,2000,0.15,false)");
        sql.update("INSERT INTO vehicles(id,company_id,vehicle_type_id,name,license_plate,status) VALUES(1,1,1,'Fixture','TEST-1','AVAILABLE')");
        sql.update("INSERT INTO trips(id,company_id,created_by_dispatcher_id,vehicle_id,status) VALUES(10,1,8,1,'PLANNED'),(11,1,8,1,'PLANNED')");
    }

    static void requirement(long id, Long tripId, int firstPackage, int count) {
        sql.update("INSERT INTO delivery_requirements(id,company_id,trip_id,destination,deadline,priority,status,created_at) VALUES(?,1,?,'Fixture',localtimestamp + interval '1 day','NORMAL','ASSIGNED',localtimestamp)", id, tripId);
        for (int i = firstPackage; i < firstPackage + count; i++) {
            sql.update("INSERT INTO packages(id,company_id,package_code,qr_token,handling_class,is_pinned,status) VALUES(?,1,?,?,'STANDARD',false,'PLANNED')", i, "FIX-" + i, "fixture-" + i);
            sql.update("INSERT INTO delivery_requirement_packages(delivery_requirement_id,package_id) VALUES(?,?)", id, i);
        }
    }

    static void deliveryStop(long id, long tripId, Long requirementId, int sequence) {
        sql.update("INSERT INTO delivery_stops(id,trip_id,delivery_requirement_id,stop_sequence,status) VALUES(?,?,?,?,'PENDING')", id, tripId, requirementId, sequence);
    }

    @Test void countsOnlyPackagesTheOptimizerJoinsToAStopOfTheSameTrip() {
        requirement(70, 10L, 1, 3);   // có điểm giao trên chuyến 10: OptimizeService đọc 3 kiện
        requirement(71, 10L, 101, 2); // chưa có điểm giao: OptimizeService không đọc (và từ chối cả lần chạy)
        requirement(72, 11L, 201, 4); // chuyến khác
        deliveryStop(1, 10, 70L, 1);
        deliveryStop(2, 10, null, 2);         // điểm thêm tay, không thuộc yêu cầu nào
        deliveryStop(3, 11, 72L, 1);

        assertEquals(3L, packages.countPackagesSentToOptimizer(10L));
        assertEquals(4L, packages.countPackagesSentToOptimizer(11L));
        assertEquals(5, packages.findByRequirementTripId(10L).size());
        assertEquals(0L, packages.countPackagesSentToOptimizer(99L));
    }

    @Test void idsFollowTheOptimizerOrderStopFirstThenPackage() {
        requirement(70, 10L, 1, 2);
        requirement(71, 10L, 101, 2);
        requirement(72, 10L, 201, 1); // chưa có điểm giao: OptimizeService không đọc
        deliveryStop(1, 10, 70L, 2);
        deliveryStop(2, 10, 71L, 1);

        assertEquals(java.util.List.of(101L, 102L, 1L, 2L), packages.findIdsSentToOptimizer(10L));
        assertEquals(java.util.List.of(), packages.findIdsSentToOptimizer(99L));
    }

    @Test void largeTripCountsEveryPackage() {
        requirement(80, 10L, 1, 250);
        requirement(81, 10L, 1001, 250);
        deliveryStop(1, 10, 80L, 1);
        deliveryStop(2, 10, 81L, 2);
        assertEquals(500L, packages.countPackagesSentToOptimizer(10L));
    }
}
