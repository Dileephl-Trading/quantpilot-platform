ALTER TABLE execution_request ALTER COLUMN order_id DROP NOT NULL;
ALTER TABLE execution_request ADD COLUMN broker_tag VARCHAR(20);
ALTER TABLE execution_request ADD COLUMN submission_alerted_at TIMESTAMP WITH TIME ZONE;

CREATE UNIQUE INDEX ux_execution_request_broker_tag
    ON execution_request (broker_tag) WHERE broker_tag IS NOT NULL;

CREATE UNIQUE INDEX ux_execution_request_unconfirmed_symbol
    ON execution_request (symbol) WHERE order_id IS NULL AND status = 'UNKNOWN';

CREATE UNIQUE INDEX ux_execution_request_active_square_off
    ON execution_request (symbol)
    WHERE exit_role = 'SQUARE_OFF'
      AND status IN ('UNKNOWN', 'PENDING', 'OPEN', 'PARTIALLY_FILLED');
