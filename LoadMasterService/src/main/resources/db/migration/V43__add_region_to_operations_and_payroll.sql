-- Add optional region columns (I, II, III, IV) for regional operations & 2027 payroll.
-- Safe and idempotent; existing records remain valid with NULL region until assigned.

ALTER TABLE IF EXISTS public.company_warehouses
    ADD COLUMN IF NOT EXISTS region VARCHAR(4);

ALTER TABLE IF EXISTS public.users
    ADD COLUMN IF NOT EXISTS region VARCHAR(4);

ALTER TABLE IF EXISTS public.trips
    ADD COLUMN IF NOT EXISTS region VARCHAR(4),
    ADD COLUMN IF NOT EXISTS destination_warehouse_id BIGINT REFERENCES public.company_warehouses(id);

ALTER TABLE IF EXISTS public.delivery_requirements
    ADD COLUMN IF NOT EXISTS region VARCHAR(4);

ALTER TABLE IF EXISTS public.company_payroll_rates
    ADD COLUMN IF NOT EXISTS region VARCHAR(4);
