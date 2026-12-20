ALTER TABLE user_preferences
    ADD COLUMN IF NOT EXISTS commuter_criteria_json TEXT,
    ADD COLUMN IF NOT EXISTS rural_criteria_json TEXT;
