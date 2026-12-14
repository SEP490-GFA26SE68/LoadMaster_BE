CREATE TABLE IF NOT EXISTS public.regional_payroll_rates (
    id BIGSERIAL PRIMARY KEY,
    company_id BIGINT NOT NULL REFERENCES public.companies(id),
    region VARCHAR(4) NOT NULL CHECK (region IN ('I','II','III','IV')),
    effective_from DATE NOT NULL CHECK (EXTRACT(DAY FROM effective_from) = 1),
    monthly NUMERIC(18,0) NOT NULL CHECK (monthly > 0),
    UNIQUE(company_id, region, effective_from)
);
