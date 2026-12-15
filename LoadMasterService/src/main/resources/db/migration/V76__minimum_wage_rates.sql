-- Shared rates by effective date. Company overrides remain in regional_payroll_rates.
CREATE TABLE IF NOT EXISTS public.minimum_wage_rates (
    id BIGSERIAL PRIMARY KEY,
    region VARCHAR(4) NOT NULL CHECK (region IN ('I','II','III','IV')),
    effective_from DATE NOT NULL,
    monthly INTEGER NOT NULL CHECK (monthly > 0),
    hourly INTEGER NOT NULL CHECK (hourly > 0),
    decree VARCHAR(100) NOT NULL,
    synced_at TIMESTAMPTZ,
    UNIQUE (region, effective_from)
);

INSERT INTO public.minimum_wage_rates (region, effective_from, monthly, hourly, decree) VALUES
    ('I',   '2026-01-01', 5310000, 25500, '293/2025/NĐ-CP'),
    ('II',  '2026-01-01', 4730000, 22700, '293/2025/NĐ-CP'),
    ('III', '2026-01-01', 4140000, 20000, '293/2025/NĐ-CP'),
    ('IV',  '2026-01-01', 3700000, 17800, '293/2025/NĐ-CP'),
    ('I',   '2027-01-01', 5700000, 27400, '399/2026/NĐ-CP'),
    ('II',  '2027-01-01', 5080000, 24400, '399/2026/NĐ-CP'),
    ('III', '2027-01-01', 4450000, 21400, '399/2026/NĐ-CP'),
    ('IV',  '2027-01-01', 4040000, 19400, '399/2026/NĐ-CP')
ON CONFLICT (region, effective_from) DO NOTHING;
