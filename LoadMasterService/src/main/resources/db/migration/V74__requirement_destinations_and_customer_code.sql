-- Một yêu cầu giao nhiều điểm đến; mã kiện khách tách khỏi mã hệ thống; file Excel đính kèm.
-- Stop lịch sử của chuyến đã huỷ không giữ FK yêu cầu (unique không chặn gán lại).

CREATE TABLE IF NOT EXISTS delivery_requirement_destinations (
    id BIGSERIAL PRIMARY KEY,
    delivery_requirement_id BIGINT NOT NULL REFERENCES delivery_requirements (id) ON DELETE CASCADE,
    sequence_no INT NOT NULL,
    stop_name VARCHAR(150),
    address VARCHAR(255) NOT NULL,
    latitude NUMERIC(10, 7),
    longitude NUMERIC(10, 7)
);

CREATE UNIQUE INDEX IF NOT EXISTS uk_req_dest_seq
    ON delivery_requirement_destinations (delivery_requirement_id, sequence_no);

INSERT INTO delivery_requirement_destinations (
    delivery_requirement_id, sequence_no, stop_name, address, latitude, longitude
)
SELECT id, 1, destination, destination, destination_lat, destination_lng
FROM delivery_requirements dr
WHERE NOT EXISTS (
    SELECT 1 FROM delivery_requirement_destinations d
    WHERE d.delivery_requirement_id = dr.id
);

ALTER TABLE packages
    ADD COLUMN IF NOT EXISTS customer_package_code VARCHAR(100);

ALTER TABLE packages
    ADD COLUMN IF NOT EXISTS requirement_destination_id BIGINT
        REFERENCES delivery_requirement_destinations (id);

CREATE INDEX IF NOT EXISTS idx_packages_customer_package_code
    ON packages (company_id, customer_package_code);

CREATE TABLE IF NOT EXISTS delivery_requirement_files (
    id BIGSERIAL PRIMARY KEY,
    delivery_requirement_id BIGINT NOT NULL UNIQUE
        REFERENCES delivery_requirements (id) ON DELETE CASCADE,
    file_name VARCHAR(255) NOT NULL,
    content_type VARCHAR(100),
    content BYTEA NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

ALTER TABLE delivery_stops
    ADD COLUMN IF NOT EXISTS requirement_destination_id BIGINT
        REFERENCES delivery_requirement_destinations (id);

UPDATE delivery_stops ds
SET requirement_destination_id = d.id
FROM delivery_requirement_destinations d
WHERE ds.delivery_requirement_id = d.delivery_requirement_id
  AND d.sequence_no = 1
  AND ds.requirement_destination_id IS NULL;

UPDATE packages p
SET requirement_destination_id = d.id
FROM delivery_requirement_packages rp
JOIN delivery_requirement_destinations d
  ON d.delivery_requirement_id = rp.delivery_requirement_id
 AND d.sequence_no = 1
WHERE rp.package_id = p.id
  AND p.requirement_destination_id IS NULL;

DROP INDEX IF EXISTS uk_delivery_stops_requirement;

CREATE UNIQUE INDEX IF NOT EXISTS uk_delivery_stops_requirement_destination
    ON delivery_stops (requirement_destination_id)
    WHERE requirement_destination_id IS NOT NULL;

-- Chuyến đã huỷ: gỡ FK để yêu cầu gán được chuyến khác.
UPDATE delivery_stops ds
SET delivery_requirement_id = NULL,
    requirement_destination_id = NULL
FROM trips t
WHERE ds.trip_id = t.id
  AND t.status = 'CANCELLED';
