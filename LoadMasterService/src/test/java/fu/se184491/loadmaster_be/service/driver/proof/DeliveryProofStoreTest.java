package fu.se184491.loadmaster_be.service.driver.proof;

import fu.se184491.loadmaster_be.constant.driver.ProofFileKind;
import fu.se184491.loadmaster_be.support.H2Migrations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;

import javax.sql.DataSource;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Kho bằng chứng giao hàng trên đúng file V64. */
class DeliveryProofStoreTest {

    private static final Instant AT = Instant.parse("2026-12-01T03:00:00Z");
    private static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3};
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 9};

    private JdbcTemplate jdbc;
    private DeliveryProofStore store;

    @BeforeEach
    void setUp() {
        DataSource database = H2Migrations.database("proofs");
        jdbc = new JdbcTemplate(database);
        jdbc.execute("create table delivery_stops (id bigint primary key)");
        jdbc.update("insert into delivery_stops (id) values (30), (31)");
        H2Migrations.run(database, "V64__delivery_proofs.sql");
        store = new DeliveryProofStore(jdbc, new DataSourceTransactionManager(database));
    }

    private void save(long stopId, String recipient, List<DeliveryProofStore.NewFile> files) {
        store.replace(new DeliveryProofStore.NewProof(1L, 10L, stopId, recipient, 8L, "Tài xế A", AT), files);
    }

    private static DeliveryProofStore.NewFile photo(byte[] content) {
        return new DeliveryProofStore.NewFile(ProofFileKind.PHOTO, "image/jpeg", content);
    }

    private static DeliveryProofStore.NewFile signature() {
        return new DeliveryProofStore.NewFile(ProofFileKind.SIGNATURE, "image/png", PNG);
    }

    @Test
    void readsBackWhatWasSavedInOrder() {
        save(31L, "Chị Lan", List.of(photo(JPEG), photo(JPEG), signature()));
        save(30L, null, List.of(signature()));

        List<DeliveryProofStore.StopProof> proofs = store.ofTrip(10L);

        assertThat(proofs).extracting(DeliveryProofStore.StopProof::stopId).containsExactlyInAnyOrder(30L, 31L);
        DeliveryProofStore.StopProof lan = proofs.stream().filter(p -> p.stopId() == 31L).findFirst().orElseThrow();
        assertThat(lan.recipientName()).isEqualTo("Chị Lan");
        assertThat(lan.capturedName()).isEqualTo("Tài xế A");
        assertThat(lan.capturedAt()).isEqualTo(AT);
        assertThat(lan.files()).extracting(DeliveryProofStore.FileMeta::kind)
                .containsExactly(ProofFileKind.PHOTO, ProofFileKind.PHOTO, ProofFileKind.SIGNATURE);
        assertThat(lan.files().getFirst().sizeBytes()).isEqualTo(JPEG.length);
        assertThat(store.ofTrip(11L)).isEmpty();
    }

    @Test
    void sendingAgainReplacesTheWholeProof() {
        save(30L, "Anh Bình", List.of(photo(JPEG), photo(JPEG), signature()));
        save(30L, "Chị Lan", List.of(photo(JPEG)));

        assertThat(store.ofTrip(10L)).singleElement().satisfies(proof -> {
            assertThat(proof.recipientName()).isEqualTo("Chị Lan");
            assertThat(proof.files()).hasSize(1);
        });
        assertThat(jdbc.queryForObject("select count(*) from delivery_proof_files", Integer.class)).isEqualTo(1);
    }

    @Test
    void fileContentIsReadOnlyThroughItsOwnTrip() {
        save(30L, null, List.of(photo(JPEG)));
        long fileId = store.ofTrip(10L).getFirst().files().getFirst().id();

        assertThat(store.file(10L, fileId)).hasValueSatisfying(file -> {
            assertThat(file.contentType()).isEqualTo("image/jpeg");
            assertThat(file.content()).isEqualTo(JPEG);
        });
        assertThat(store.file(11L, fileId)).isEmpty();
    }

    @Test
    void deletingTheStopDeletesItsProof() {
        save(30L, null, List.of(photo(JPEG)));
        jdbc.update("delete from delivery_stops where id = 30");
        assertThat(jdbc.queryForObject("select count(*) from delivery_proof_files", Integer.class)).isZero();
    }

    @Test
    void withoutTheMigrationTheStoreSaysItIsUnavailable() {
        DataSource empty = H2Migrations.database("no-proofs");
        assertThat(new DeliveryProofStore(new JdbcTemplate(empty), new DataSourceTransactionManager(empty)).available()).isFalse();
        assertThat(store.available()).isTrue();
    }
}
