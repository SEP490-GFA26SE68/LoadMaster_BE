-- Hạn giao riêng từng điểm đến của yêu cầu (Excel nhiều điểm).

ALTER TABLE delivery_requirement_destinations
    ADD COLUMN IF NOT EXISTS deadline TIMESTAMP;

UPDATE delivery_requirement_destinations d
SET deadline = dr.deadline
FROM delivery_requirements dr
WHERE d.delivery_requirement_id = dr.id
  AND d.deadline IS NULL;
