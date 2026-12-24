-- V2: Additive migration adding external_issuer to core_identity.users
-- and replacing single-column external_subject_id uniqueness with (external_issuer, external_subject_id).

ALTER TABLE core_identity.users
    ADD COLUMN external_issuer VARCHAR(512);

UPDATE core_identity.users
SET external_issuer = 'https://legacy.invalid'
WHERE external_issuer IS NULL;

ALTER TABLE core_identity.users
    ALTER COLUMN external_issuer SET NOT NULL;

ALTER TABLE core_identity.users
    DROP CONSTRAINT users_external_subject_id_key;

ALTER TABLE core_identity.users
    ADD CONSTRAINT uq_users_external_identity UNIQUE (external_issuer, external_subject_id);
