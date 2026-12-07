-- V70: Add optional company_code to trial_registration_sessions and signer_device to guest_registration_sessions
ALTER TABLE trial_registration_sessions ADD COLUMN IF NOT EXISTS company_code VARCHAR(50);
ALTER TABLE guest_registration_sessions ADD COLUMN IF NOT EXISTS signer_device VARCHAR(255);
