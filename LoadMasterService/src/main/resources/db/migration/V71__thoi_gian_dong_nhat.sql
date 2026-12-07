-- Mọi cột thời gian dùng một kiểu: timestamp(0) = giờ Việt Nam (Asia/Ho_Chi_Minh), không múi giờ, không phần lẻ giây.
-- Trước đây có ba kiểu: timestamptz (hiện kèm "+0700"), timestamp có micro giây, và varchar(19) "yyyy-MM-dd HH:mm:ss".
-- Ứng dụng chạy giờ Việt Nam (LoadMasterBeApplication, TZ của Docker), nên giờ trong cột là giờ VN mà ứng dụng đọc ghi.
--
--   1. varchar(19) → timestamp(0): giá trị giữ nguyên (đã là giờ VN). Bỏ các ràng buộc so chuỗi, dựng lại ràng buộc thứ tự
--      bằng phép so thời gian.
--   2. timestamptz → timestamp(0): đổi thời điểm sang giờ VN rồi cắt phần lẻ giây. Giữ nguyên timestamptz cho bốn cột máy
--      dùng nội bộ, chỉ so với clock_timestamp() trong SQL và ở OptimizeService (không ai đọc trên màn):
--      optimization_jobs.dispatch_expires_at / lease_expires_at / execution_started_at, driver_request_keys.created_at.
--      Riêng nhật ký PLAN_APPROVED do OptimizeService ghi (new_values có "approved_by"): dịch vụ này ghi giờ VN không múi
--      giờ vào cột timestamptz nên PostgreSQL hiểu thành giờ UTC (lệch +7 giờ). Giờ VN đúng là giá trị UTC đã lưu.
--   3. timestamp(6) → timestamp(0): cắt phần lẻ giây.
--   Cột có mặc định theo giờ máy chủ (clock_timestamp(), now()) đổi sang giờ VN tường minh, không phụ thuộc múi giờ phiên.
--
-- Chạy lại an toàn: chỉ đổi cột còn ở kiểu cũ; bảng không có thì bỏ qua. Chạy tay trên DB dùng chung: sao lưu, chạy file này,
-- rồi mới deploy LoadMasterService (ddl-auto: validate đòi kiểu mới).

DO $$
DECLARE
    vn CONSTANT text := 'Asia/Ho_Chi_Minh';
    vn_now CONSTANT text := 'date_trunc(''second'', clock_timestamp() AT TIME ZONE ''Asia/Ho_Chi_Minh'')';
    r record;
    had_default boolean;
BEGIN
    -- Chỉ trong giao dịch này (kể cả khi chạy ngoài BEGIN): múi giờ phiên là giờ VN, để trong lúc đổi, ràng buộc so một cột
    -- đã đổi với một cột chưa đổi (vehicle_warehouse_transfers) vẫn so đúng thời điểm; chờ khoá quá 15 giây thì huỷ cả lần chạy.
    PERFORM set_config('TimeZone', vn, true);
    PERFORM set_config('lock_timeout', '15s', true);

    -- 1. varchar(19) → timestamp(0)
    DROP TABLE IF EXISTS v71_text_columns;
    CREATE TEMP TABLE v71_text_columns (table_name text, column_name text) ON COMMIT DROP;
    INSERT INTO v71_text_columns VALUES
        ('company_dispatcher_payroll_rates', 'created_at'),
        ('company_payroll_rates', 'created_at'),
        ('company_subscriptions', 'started_at'),
        ('company_subscriptions', 'expires_at'),
        ('company_warehouse_payroll_rates', 'created_at'),
        ('credit_transactions', 'created_at'),
        ('dispatcher_base_salary_overrides', 'created_at'),
        ('dispatcher_payroll_periods', 'locked_at'),
        ('driver_base_salary_overrides', 'created_at'),
        ('payment_transactions', 'created_at'),
        ('payment_transactions', 'updated_at'),
        ('payroll_periods', 'locked_at'),
        ('support_tickets', 'created_at'),
        ('support_tickets', 'resolved_at'),
        ('support_tickets', 'updated_at'),
        ('ticket_replies', 'created_at'),
        ('trial_account_requests', 'created_at'),
        ('trial_account_requests', 'resolved_at'),
        ('trial_registration_sessions', 'created_at'),
        ('trial_registration_sessions', 'expires_at'),
        ('trial_registration_sessions', 'otp_expires_at'),
        ('trial_registration_sessions', 'otp_resend_allowed_at'),
        ('users', 'created_at'),
        ('users', 'updated_at'),
        ('warehouse_base_salary_overrides', 'created_at'),
        ('warehouse_payroll_periods', 'locked_at');

    -- Ràng buộc so chuỗi (định dạng, thứ tự) của các cột đó: không còn nghĩa khi cột là thời gian
    FOR r IN
        SELECT c.conrelid::regclass AS tbl, c.conname
        FROM pg_constraint c
        JOIN pg_class t ON t.oid = c.conrelid
        JOIN pg_namespace n ON n.oid = t.relnamespace
        WHERE c.contype = 'c' AND n.nspname = 'public'
          AND t.relname IN (SELECT DISTINCT table_name FROM v71_text_columns)
          AND pg_get_constraintdef(c.oid) ~ '_at\)::text'
    LOOP
        EXECUTE format('ALTER TABLE %s DROP CONSTRAINT %I', r.tbl, r.conname);
    END LOOP;

    FOR r IN
        SELECT c.table_name, c.column_name, c.column_default
        FROM information_schema.columns c
        JOIN v71_text_columns w USING (table_name, column_name)
        WHERE c.table_schema = 'public' AND c.data_type IN ('character varying', 'text')
    LOOP
        -- Mặc định dạng chuỗi (to_char(...)) không tự đổi kiểu được: bỏ trước, đặt lại theo giờ VN sau
        had_default := r.column_default IS NOT NULL;
        IF had_default THEN
            EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I DROP DEFAULT', r.table_name, r.column_name);
        END IF;
        EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I TYPE timestamp(0) USING NULLIF(btrim(%I), '''')::timestamp',
                       r.table_name, r.column_name, r.column_name);
        IF had_default THEN
            EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I SET DEFAULT %s', r.table_name, r.column_name, vn_now);
        END IF;
    END LOOP;

    -- 2. timestamptz → timestamp(0) giờ VN, trừ bốn cột máy
    FOR r IN
        SELECT c.table_name, c.column_name, c.column_default
        FROM information_schema.columns c
        WHERE c.table_schema = 'public' AND c.data_type = 'timestamp with time zone'
          AND (c.table_name, c.column_name) NOT IN (
              ('optimization_jobs', 'dispatch_expires_at'),
              ('optimization_jobs', 'lease_expires_at'),
              ('optimization_jobs', 'execution_started_at'),
              ('driver_request_keys', 'created_at'))
    LOOP
        had_default := r.column_default IS NOT NULL;
        IF had_default THEN
            EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I DROP DEFAULT', r.table_name, r.column_name);
        END IF;
        IF r.table_name = 'audit_logs' AND r.column_name = 'created_at' THEN
            EXECUTE format('ALTER TABLE public.audit_logs ALTER COLUMN created_at TYPE timestamp(0) USING date_trunc(''second'','
                           || ' CASE WHEN action_type = ''PLAN_APPROVED'' AND new_values::jsonb ? ''approved_by'''
                           || ' THEN created_at AT TIME ZONE ''UTC'' ELSE created_at AT TIME ZONE %L END)', vn);
        ELSE
            EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I TYPE timestamp(0) USING date_trunc(''second'', %I AT TIME ZONE %L)',
                           r.table_name, r.column_name, r.column_name, vn);
        END IF;
        IF had_default THEN
            EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I SET DEFAULT %s', r.table_name, r.column_name, vn_now);
        END IF;
    END LOOP;

    -- 3. timestamp có phần lẻ giây → timestamp(0)
    FOR r IN
        SELECT c.table_name, c.column_name, c.column_default
        FROM information_schema.columns c
        WHERE c.table_schema = 'public' AND c.data_type = 'timestamp without time zone'
          AND c.datetime_precision IS DISTINCT FROM 0
          AND c.table_name <> 'flyway_schema_history'
    LOOP
        EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I TYPE timestamp(0) USING date_trunc(''second'', %I)',
                       r.table_name, r.column_name, r.column_name);
        IF r.column_default ~* '(now\(\)|clock_timestamp|current_timestamp|localtimestamp)' THEN
            EXECUTE format('ALTER TABLE public.%I ALTER COLUMN %I SET DEFAULT %s', r.table_name, r.column_name, vn_now);
        END IF;
    END LOOP;

    -- Ràng buộc thứ tự, dựng lại bằng phép so thời gian (tên cũ); chỉ khi bảng có đủ các cột, đều đã là timestamp
    FOR r IN
        SELECT * FROM (VALUES
            ('company_subscriptions', 'chk_company_subscriptions_expires_after_started', ARRAY['started_at', 'expires_at'],
             'started_at IS NULL OR expires_at IS NULL OR expires_at >= started_at'),
            ('payment_transactions', 'chk_payment_transactions_updated_after_created', ARRAY['created_at', 'updated_at'],
             'updated_at >= created_at'),
            ('support_tickets', 'chk_support_tickets_resolved_after_created', ARRAY['created_at', 'resolved_at'],
             'created_at IS NULL OR resolved_at IS NULL OR resolved_at >= created_at'),
            ('trial_account_requests', 'chk_trial_account_requests_resolved_after_created', ARRAY['created_at', 'resolved_at'],
             'resolved_at IS NULL OR resolved_at >= created_at'),
            ('trial_registration_sessions', 'chk_trial_reg_timestamps_after_created',
             ARRAY['created_at', 'expires_at', 'otp_expires_at', 'otp_resend_allowed_at'],
             'expires_at >= created_at AND (otp_expires_at IS NULL OR otp_expires_at >= created_at)'
             || ' AND (otp_resend_allowed_at IS NULL OR otp_resend_allowed_at >= created_at)'),
            ('users', 'chk_users_updated_after_created', ARRAY['created_at', 'updated_at'], 'updated_at >= created_at')
        ) AS k(table_name, conname, columns, expr)
        WHERE (SELECT count(*) FROM information_schema.columns c
               WHERE c.table_schema = 'public' AND c.table_name = k.table_name AND c.column_name = ANY (k.columns)
                 AND c.data_type = 'timestamp without time zone') = cardinality(k.columns)
    LOOP
        EXECUTE format('ALTER TABLE public.%I DROP CONSTRAINT IF EXISTS %I', r.table_name, r.conname);
        EXECUTE format('ALTER TABLE public.%I ADD CONSTRAINT %I CHECK (%s)', r.table_name, r.conname, r.expr);
    END LOOP;
END $$;
