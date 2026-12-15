-- Exclusive end date. Earlier months keep their original company rates after a reset.
ALTER TABLE public.regional_payroll_rates
    ADD COLUMN IF NOT EXISTS effective_until DATE
    CHECK (effective_until > effective_from AND EXTRACT(DAY FROM effective_until) = 1);
