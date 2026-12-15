-- NULL keeps existing company rates on the effective regional hourly minimum.
ALTER TABLE public.regional_payroll_rates
    ADD COLUMN IF NOT EXISTS hourly NUMERIC(18,0) CHECK (hourly > 0);
