-- Simulated monthly momentum portfolio. Nothing here is linked to broker orders.
CREATE TABLE momentum_paper_account (
    id SMALLINT PRIMARY KEY CHECK (id = 1),
    enabled BOOLEAN NOT NULL,
    starting_capital NUMERIC(19, 2) NOT NULL CHECK (starting_capital > 0),
    cash NUMERIC(19, 2) NOT NULL CHECK (cash >= 0),
    started_on DATE NOT NULL,
    last_session DATE,
    last_review DATE,
    sessions_since_review INTEGER NOT NULL DEFAULT 0,
    benchmark_start NUMERIC(19, 4)
);

CREATE TABLE momentum_paper_holding (
    symbol VARCHAR(64) PRIMARY KEY,
    quantity BIGINT NOT NULL CHECK (quantity > 0),
    cost NUMERIC(19, 2) NOT NULL,
    bought_on DATE NOT NULL,
    last_price NUMERIC(19, 4) NOT NULL,
    last_price_on DATE NOT NULL
);

CREATE TABLE momentum_paper_trade (
    id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    trade_date DATE NOT NULL,
    symbol VARCHAR(64) NOT NULL,
    side VARCHAR(4) NOT NULL CHECK (side IN ('BUY', 'SELL')),
    quantity BIGINT NOT NULL,
    price NUMERIC(19, 4) NOT NULL,
    charges NUMERIC(19, 2) NOT NULL,
    realised_pnl NUMERIC(19, 2),
    UNIQUE (trade_date, symbol, side)
);

CREATE TABLE momentum_paper_value (
    session_date DATE PRIMARY KEY,
    portfolio_value NUMERIC(19, 2) NOT NULL,
    benchmark_value NUMERIC(19, 2) NOT NULL
);
