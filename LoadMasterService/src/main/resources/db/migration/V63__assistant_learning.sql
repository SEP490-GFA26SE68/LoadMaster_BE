-- Trợ lý AI học từ người dùng: đánh giá câu trả lời, lượt hỏng, kết cục của thẻ đề xuất, và kho kiến thức do người duyệt.
-- Không khoá ngoại tới users / companies (như V53): xoá tài khoản hay công ty không vấp lịch sử trợ lý. JSON để kiểu TEXT.
-- Backend chỉ đọc ghi các bảng này bằng JDBC (không có entity) và tự tắt tính năng học khi chưa có bảng, nên chạy file
-- này trước hay sau khi triển khai bản mới đều không làm hỏng các endpoint cũ của trợ lý.
-- Kiểu thời gian viết TIMESTAMP WITH TIME ZONE (cùng kiểu với TIMESTAMPTZ của V53): test chạy chính file này trên H2,
-- vốn không nhận tên viết tắt. Chạy SAU V53 (khoá ngoại tới assistant_messages).

-- Một tin trợ lý có tối đa một đánh giá; đổi ý thì ghi đè dòng cũ.
CREATE TABLE IF NOT EXISTS assistant_feedback (
    id         BIGSERIAL                PRIMARY KEY,
    message_id BIGINT                   NOT NULL UNIQUE REFERENCES assistant_messages (id),
    rating     VARCHAR(4)               NOT NULL,          -- UP | DOWN
    reason     VARCHAR(20)              NULL,              -- WRONG | MISSING | UNCLEAR | OTHER (chỉ khi DOWN)
    note       VARCHAR(300)             NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at TIMESTAMP WITH TIME ZONE NOT NULL
);

-- Lượt hỏi hỏng sau khi đã qua giới hạn lượt và ngân sách (mô hình lỗi, hết giờ, trả lời rỗng...). conversation_id trống
-- khi hội thoại chưa kịp tạo; question đã cắt ở 1.000 ký tự.
CREATE TABLE IF NOT EXISTS assistant_turn_failures (
    id              BIGSERIAL                PRIMARY KEY,
    conversation_id BIGINT                   NULL,
    user_id         BIGINT                   NULL,
    company_id      BIGINT                   NULL,
    channel         VARCHAR(20)              NOT NULL,     -- PUBLIC | APP
    question        TEXT                     NOT NULL,
    error_code      VARCHAR(64)              NOT NULL,     -- tên ErrorCode, hoặc UNEXPECTED
    duration_ms     INT                      NOT NULL,
    tokens          INT                      NOT NULL,
    created_at      TIMESTAMP WITH TIME ZONE NOT NULL
);

-- Thẻ đề xuất đã gửi cho người dùng và kết cục ứng dụng báo về; một thẻ một dòng, kết cục đầu tiên thắng.
CREATE TABLE IF NOT EXISTS assistant_cards (
    id         BIGSERIAL                PRIMARY KEY,
    card_id    VARCHAR(40)              NOT NULL UNIQUE,
    message_id BIGINT                   NOT NULL REFERENCES assistant_messages (id),
    type       VARCHAR(40)              NOT NULL,
    trip_code  VARCHAR(60)              NULL,
    item_count INT                      NOT NULL,
    status     VARCHAR(12)              NOT NULL,          -- OPEN | DONE | PARTIAL | FAILED | DISMISSED
    ok_count   INT                      NULL,
    fail_codes TEXT                     NULL,              -- mảng JSON các mã lỗi ứng dụng báo
    created_at TIMESTAMP WITH TIME ZONE NOT NULL,
    decided_at TIMESTAMP WITH TIME ZONE NULL
);

-- Kiến thức bổ sung do người có quyền soạn và duyệt; chỉ mục APPROVED mới vào prompt của trợ lý.
CREATE TABLE IF NOT EXISTS assistant_knowledge (
    id            BIGSERIAL                PRIMARY KEY,
    status        VARCHAR(10)              NOT NULL,       -- DRAFT | APPROVED | REJECTED | RETIRED
    audience      VARCHAR(10)              NOT NULL,       -- PUBLIC | APP
    title         VARCHAR(120)             NOT NULL,
    body          VARCHAR(600)             NOT NULL,
    eval_question VARCHAR(500)             NULL,
    eval_expect   VARCHAR(500)             NULL,
    source_count  INT                      NOT NULL DEFAULT 0,
    created_by    BIGINT                   NULL,
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    decided_by    BIGINT                   NULL,
    decided_at    TIMESTAMP WITH TIME ZONE NULL,
    updated_at    TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_assistant_turn_failures_created_at ON assistant_turn_failures (created_at);
CREATE INDEX IF NOT EXISTS idx_assistant_knowledge_status ON assistant_knowledge (status);
