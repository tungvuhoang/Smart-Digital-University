-- Retain the seventh canonical row field across page commits and process restarts.
ALTER TABLE snapshot_staging ADD COLUMN course_code varchar(50) NOT NULL CHECK (length(course_code) > 0);
