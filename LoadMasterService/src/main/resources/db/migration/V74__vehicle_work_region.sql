-- Existing vehicles stay unassigned until their operating region is known.
ALTER TABLE public.vehicles
    ADD COLUMN IF NOT EXISTS region VARCHAR(4)
    CHECK (region IN ('I', 'II', 'III', 'IV'));

CREATE INDEX IF NOT EXISTS idx_vehicles_company_region
    ON public.vehicles (company_id, region);
