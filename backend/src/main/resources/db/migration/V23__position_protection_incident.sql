ALTER TABLE execution_request ADD COLUMN protection_incident TEXT;

CREATE INDEX ix_execution_request_protection_incident
    ON execution_request (symbol) WHERE protection_incident IS NOT NULL;
