package fu.se184491.loadmaster_be.service.driver.proof;

import fu.se184491.loadmaster_be.constant.driver.ProofFileKind;
import fu.se184491.loadmaster_be.helpers.TablePresence;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Ảnh và chữ ký của từng điểm giao (bảng V64), chỉ bằng JDBC: chưa chạy migration thì tính năng tự ẩn, app vẫn khởi động. */
@Component
public class DeliveryProofStore {

    public record NewProof(Long companyId, Long tripId, Long stopId, String recipientName, Long capturedBy,
                           String capturedName, Instant capturedAt) {
    }

    public record NewFile(ProofFileKind kind, String contentType, byte[] content) {
    }

    public record FileMeta(long id, ProofFileKind kind, String contentType, int sizeBytes) {
    }

    public record StopProof(long id, long stopId, String recipientName, String capturedName, Instant capturedAt,
                            List<FileMeta> files) {
    }

    public record FileContent(String contentType, byte[] content) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate writes;
    private final TablePresence presence;

    public DeliveryProofStore(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
        this.jdbc = jdbc;
        this.writes = new TransactionTemplate(transactionManager);
        this.presence = new TablePresence(jdbc, transactionManager, Clock.systemUTC(), "bằng chứng giao hàng",
                List.of("delivery_proofs", "delivery_proof_files"));
    }

    public boolean available() {
        return presence.available();
    }

    /** Thay cả bản của điểm giao. Nơi gọi giữ khoá chuyến nên hai lần gửi của cùng một điểm không chạy xen nhau. */
    public void replace(NewProof proof, List<NewFile> files) {
        writes.executeWithoutResult(status -> {
            jdbc.update("delete from delivery_proofs where stop_id = ?", proof.stopId());
            jdbc.update("""
                            insert into delivery_proofs
                                (company_id, trip_id, stop_id, recipient_name, captured_by, captured_name, captured_at)
                            values (?, ?, ?, ?, ?, ?, ?)
                            """, proof.companyId(), proof.tripId(), proof.stopId(), proof.recipientName(), proof.capturedBy(),
                    proof.capturedName(), Timestamp.from(proof.capturedAt()));
            Long proofId = jdbc.queryForObject("select id from delivery_proofs where stop_id = ?", Long.class, proof.stopId());
            for (int i = 0; i < files.size(); i++) {
                NewFile file = files.get(i);
                jdbc.update("""
                                insert into delivery_proof_files (proof_id, kind, sort_order, content_type, size_bytes, content)
                                values (?, ?, ?, ?, ?, ?)
                                """, proofId, file.kind().name(), i, file.contentType(), file.content().length, file.content());
            }
        });
    }

    /** Không đọc nội dung ảnh. */
    public List<StopProof> ofTrip(Long tripId) {
        Map<Long, StopProof> proofs = new LinkedHashMap<>();
        jdbc.query("""
                select p.id, p.stop_id, p.recipient_name, p.captured_name, p.captured_at,
                       f.id as file_id, f.kind, f.content_type, f.size_bytes
                from delivery_proofs p
                left join delivery_proof_files f on f.proof_id = p.id
                where p.trip_id = ?
                order by p.id, f.sort_order
                """, row -> {
            long id = row.getLong("id");
            StopProof proof = proofs.get(id);
            if (proof == null) {
                proof = new StopProof(id, row.getLong("stop_id"), row.getString("recipient_name"), row.getString("captured_name"),
                        row.getTimestamp("captured_at").toInstant(), new ArrayList<>());
                proofs.put(id, proof);
            }
            long fileId = row.getLong("file_id");
            if (!row.wasNull()) {
                proof.files().add(new FileMeta(fileId, ProofFileKind.valueOf(row.getString("kind")), row.getString("content_type"),
                        row.getInt("size_bytes")));
            }
        }, tripId);
        return List.copyOf(proofs.values());
    }

    public Optional<FileContent> file(Long tripId, Long fileId) {
        return jdbc.query("""
                        select f.content_type, f.content
                        from delivery_proof_files f
                        join delivery_proofs p on p.id = f.proof_id
                        where f.id = ? and p.trip_id = ?
                        """, (row, index) -> new FileContent(row.getString("content_type"), row.getBytes("content")), fileId, tripId)
                .stream().findFirst();
    }
}
