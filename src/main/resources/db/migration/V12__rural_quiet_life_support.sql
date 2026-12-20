-- =================================================================================
-- V12: Quiet Life & Country Mode (Substantial Land, Gated Privacy, Cottages & Farmhouses)
-- =================================================================================

ALTER TABLE indexed_properties
    ADD COLUMN IF NOT EXISTS estimated_plot_acres DOUBLE PRECISION;

ALTER TABLE indexed_properties
    ADD COLUMN IF NOT EXISTS has_substantial_land BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE indexed_properties
    ADD COLUMN IF NOT EXISTS is_gated_property BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE indexed_properties
    ADD COLUMN IF NOT EXISTS rural_setting_tier VARCHAR(32);

CREATE INDEX IF NOT EXISTS idx_prop_rural_filter
    ON indexed_properties (has_substantial_land, is_gated_property, estimated_plot_acres);

ALTER TABLE user_preferences
    ADD COLUMN IF NOT EXISTS search_mode VARCHAR(32) NOT NULL DEFAULT 'COMMUTER';

ALTER TABLE user_preferences
    ADD COLUMN IF NOT EXISTS min_plot_acres DOUBLE PRECISION NOT NULL DEFAULT 0.0;

ALTER TABLE user_preferences
    ADD COLUMN IF NOT EXISTS require_substantial_land BOOLEAN NOT NULL DEFAULT FALSE;

ALTER TABLE user_preferences
    ADD COLUMN IF NOT EXISTS require_gated BOOLEAN NOT NULL DEFAULT FALSE;

-- Idempotent property_type backfill for existing cottages & farmhouses
UPDATE indexed_properties
SET property_type = 'Farmhouse'
WHERE LOWER(COALESCE(title, '')) ~ '\m(farmhouse|steading|smallholding)\M'
  AND LOWER(COALESCE(property_type, '')) NOT IN ('farmhouse', 'flat');

UPDATE indexed_properties
SET property_type = 'Cottage'
WHERE LOWER(COALESCE(title, '')) ~ '\m(cottage|crofthouse|bothy)\M'
  AND LOWER(COALESCE(property_type, '')) NOT IN ('cottage', 'farmhouse', 'flat');
