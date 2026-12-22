# Market Signal Scanner

A local, two-service application for evaluating intraday candle data and maintaining a disciplined paper-trading journal. It does **not** connect to a broker, place orders, or promise profitable trades.

## Repository layout

```text
market-signal-scanner/
├── backend/       Spring Boot API, risk engine, PostgreSQL persistence and tests
├── frontend-angular/  Angular + Material trading workspace UI
├── .github/       Continuous-integration workflow
└── README.md
```

The first strategy is deliberately conservative: it emits a `WATCH_LONG` or `WATCH_SHORT` only when all of the following agree:

- price breaks the 30-minute opening range;
- price is on the correct side of intraday VWAP;
- current volume is at least 1.5× the preceding five-candle average.

Otherwise it returns `NO_TRADE`. That is a valid and often preferred outcome.

## Safety boundaries

- This is research software, not investment advice.
- Any signal is a hypothesis, not a prediction or order instruction.
- Use paper trading first. Define position size and a hard stop before taking any real trade.
- Broker credentials are used for the optional Kite market-data connection and, only when every explicit live gate is enabled, the controlled order adapter; automatic averaging-down or “recovery” sizing is not included.

## Production baseline

The runtime is PostgreSQL only. H2 and Hibernate schema auto-update are not used. Flyway owns every schema change, and the backend starts only when its schema validates successfully.

The local production-like stack is intentionally bound to `127.0.0.1`; it is not exposed to your LAN or the public internet. It contains:

- PostgreSQL 17 with a named durable Docker volume
- Spring Boot API with Hikari connection pooling, Flyway migrations and health checks
- An immutable audit-event table for profile and trade lifecycle changes
- Pessimistic profile locks and versioned trade rows to prevent simultaneous risk decisions from consuming the same limits
- Angular built into Nginx, with `/api` reverse-proxied to the internal backend service

Create a separate, Git-ignored `.env` on your local machine and on the production server. Use `.env.example` as the template. Existing deployments should keep their database credentials and Kite session encryption key when updating the file.

Use `.env` for deployment settings (published images, frontend bind address and port, security origin, Kite callback URL), secrets, and any overrides you need. The common scanner and execution defaults are in `backend/src/main/resources/application.yml`. Docker Compose keeps the backend's network address and internal port fixed for the frontend proxy and health check.

For local testing, leave `KITE_ORDER_ROUTING_ENABLED`, `LIVE_EXECUTION_ENABLED`, and `AUTOMATED_EXECUTION_ENABLED` set to `false`. Enable `KITE_MARKET_DATA_ENABLED` after configuring Kite if you want to exercise live market data. For production with published images, set `BACKEND_IMAGE` and `FRONTEND_IMAGE` in the server's `.env`, run `docker compose pull backend frontend`, then use `docker compose up -d --no-build`. Restore the production Kite Redirect URL in the developer console before connecting there.

Create the local file once:

```bash
cp .env.example .env
# edit .env and replace POSTGRES_PASSWORD with a long unique password
```

Start the complete local stack:

```bash
docker compose --env-file .env up --build -d
```

Open `http://localhost:8080`. Check service health with:

```bash
docker compose --env-file .env ps
docker compose --env-file .env logs -f
```

Stop it with:

```bash
docker compose --env-file .env down
```

`docker compose down` preserves the PostgreSQL volume. Do not run `docker compose down -v` unless you deliberately want to erase local trade history.

## Run services during development

Requires Java 21 and Maven.

```bash
cd backend
mvn spring-boot:run
```

For development outside Docker, first start PostgreSQL through Docker Compose and export the matching `DATABASE_PASSWORD` from `.env`. The backend stores all data in PostgreSQL; it does not create a local H2 file.

## Separate frontend service

The UI is a separate Angular service in [`frontend-angular/`](frontend-angular/). It is intentionally independent from the Spring Boot process, but proxies `/api` calls to the local backend during development.

Start the backend in one terminal:

```bash
cd backend
mvn spring-boot:run
```

Then start the frontend in another:

```bash
cd frontend-angular
npm ci
npm start
```

Open `http://localhost:4200`. The interface exposes the local trading profile, order-risk preview, controlled execution console and, when Kite has been configured, the market-data workspace. Live execution remains disabled by default and is only armed through environment configuration plus the LIVE profile.

## Configurable paper-trading foundation

The dashboard starts with the agreed conservative configuration profile:

| Setting | Default |
| --- | --- |
| Mode | `PAPER` |
| Allocated capital | ₹50,000 |
| Maximum risk per trade | ₹1,000 |
| Maximum daily loss | ₹2,000 |
| Maximum trades per day | 2 |
| Maximum open positions | 1 |
| Segment/product | NSE Cash / MIS |

Use **Order risk preview** to validate a proposed order before it can reach a future broker adapter. It calculates the maximum permitted quantity as the lower of the stop-loss risk limit and the allocated-capital limit. BUY stops must be below entry and SELL stops must be above entry. The journal additionally enforces the daily loss limit, maximum trades, maximum open positions, cooldown, kill switch and one active intent per symbol. This release cannot send an order to a broker, including when a profile is saved as `DRY_RUN`.

## Evaluate candles

`POST /api/v1/signals/evaluate`

```json
{
  "symbol": "AXISBANK",
  "candles": [
    {"timestamp":"2026-11-18T09:15:00+05:30","open":1368.0,"high":1369.0,"low":1367.5,"close":1368.8,"volume":12000}
  ]
}
```

At least 12 five-minute candles are required: six for the opening range, five for the volume baseline, and the current candle. Prices use ordinary decimal values; timestamps are ISO-8601.

The response includes the detected bias, VWAP, opening-range bounds, a suggested invalidation reference, and reasons. It intentionally avoids a target price: targets should be tested and risk-managed per instrument rather than guessed by the scanner.

## Run without a market-data subscription

You can test the scanner completely offline with a local CSV containing:

```text
timestamp,open,high,low,close,volume
2026-11-18T09:15:00+05:30,1368,1369,1367,1368.8,12000
```

`CsvCandleImporter` reads these candles locally. `FiveMinuteCandleAggregator` converts ordered live ticks into *completed* five-minute candles, which prevents a partially formed candle from triggering a signal.

## Strategy research

Open **Scanner History → Strategy research** with Kite connected and NSE instruments synced.

- **Historical replay** compares the scanner and research strategies using one-minute Kite candles. Start with the Live Monitor defaults or choose different NSE stocks. Select up to 366 past calendar days and optionally split the results into development and validation periods. Results include estimated fees and slippage. The scanner must use five-minute candles.
- **Relative-Strength Continuation** tests a 15-minute stock move relative to the watchlist median, with above-normal volume for that time of day. It uses the move's range as the stop and the configured reward-to-risk multiple as the target, with a 30-minute holding limit. The hypothesis is informed by [Patnaik and Thomas's historical NSE study](https://papers.ssrn.com/sol3/papers.cfm?abstract_id=568363).
- **Price-Shock Reversal** tests a retracement after an extreme 15-minute move relative to the watchlist median. It waits for the next five-minute bar to confirm the retracement, targets the midpoint, and limits the hold to 20 minutes. The hypothesis is informed by [Tripathi and Aggarwal's Indian intraday reversal study](https://www.publishingindia.com/archive/ijfm/prior-return-effect-in-indian-stock-market-an-intra-day-analysis). Both short-horizon strategies are historical replay experiments with distinct entry and exit rules adapted to the app.
- **Retest with structure stop** takes the same setups as the live Confirmed Retest with the stop beyond the confirmation candle.
- **Before charges**, **Charges** and **Session t-stat** separate a weak signal from a signal that costs too much to trade. With this many strategies, a t-stat near 2 can be chance.
- **Volume audit** compares recorded live candles with Kite's historical bars for one symbol and date. Historical evaluations use the current scanner settings. Live candles use increments in Kite's session volume counter. The first candle after connecting is marked incomplete when coverage is partial, and the monitor attempts to restore that candle from historical data for later calculations.
- **Live paper** starts a separate simulation against the watchlist's live bid and ask quotes. It loads prior Kite volume for the same-time comparison and uses the current profile's sizing limits. Strategy replay and paper positions are held in memory.

### Short-horizon research replay

A fixed 22-stock NSE watchlist was replayed on [public Upstox minute candles](https://huggingface.co/datasets/xxparthparekhxx/indian-stock-market-minute-data) from 14 November 2025 to 13 November 2026, using the data snapshot at revision `78b0166e`. The holdout ran from 1 August through 13 November 2026. Each strategy used a ₹50,000 reference account, ₹1,000 maximum modeled risk per trade, ₹2,000 daily risk budget, at most two trades per day, and one open position. The replay used the repository's default session times. Each slippage scenario independently simulated fills and fees.

| Strategy | Holdout trades at 3 bps per side | Holdout net at 3 bps | Holdout net at 6 bps |
| --- | ---: | ---: | ---: |
| Confirmed Retest | 24 | −₹1,143 | −₹944 |
| 5-minute Opening Range Breakout | 93 | +₹32 | −₹1,842 |
| 5-minute Breakout + Opening Volume Top 5 | 87 | −₹7,784 | −₹10,177 |
| Relative-Strength Continuation | 143 | −₹10,926 | −₹14,847 |
| Price-Shock Reversal | 67 | −₹4,798 | −₹5,989 |

The two short-horizon experiments lost money at both cost levels and in each holdout calendar month, including the partial November period. The unranked opening breakout lost about ₹2,184 at 3 bps after excluding its best holdout session. The results describe this basket and replay model. The basket was selected from a later watchlist, and minute candles approximate executable fills.

## Watch suggestions and the two-week trial

**Live Monitor → Watch suggestions** lists WATCH LONG and WATCH SHORT ideas with an entry range, stop and target. You place any order yourself. They come from four rules: a break of the first five-minute candle in the five stocks with the most unusual opening volume, a confirmed breakout retest, and the intraday and daily pullbacks. The opening-volume rule compares only the stocks on the watchlist, so keep it filled with heavily traded stocks.

**Scanner History → Suggestion trial** scores every suggestion for ten sessions as a ₹50,000 trade, after Zerodha charges and slippage, beside the NIFTY 50. Results are stored in `manual_watch_outcome` and survive restarts. If the server or the Kite session was down, missing results are filled in from historical prices once Kite is connected again. Suggestions themselves are only created while the live monitor runs. The first trial starts by itself.

These classes have no access to order routing. To stop the rest of the app from placing orders too, keep `KITE_ORDER_ROUTING_ENABLED`, `LIVE_EXECUTION_ENABLED` and `AUTOMATED_EXECUTION_ENABLED` set to `false`. The trial page warns when any of them is on.

## Monthly momentum (paper only)

Open **Scanner History → Monthly momentum** and start it with a paper capital amount. It runs a simulated delivery portfolio beside the same money held in the NIFTY 50. The code in `service/momentum` reads daily candles and writes its own `momentum_paper_*` tables. It does not depend on any order-routing class, and a test enforces that.

- Every 21 trading sessions it takes the 200 NSE stocks with the highest median turnover over 60 sessions. It ranks them by the return from 252 to 21 sessions ago, divided by 60-session volatility.
- It holds up to 20 stocks, skipping any whose single share costs more than one-twentieth of the portfolio. A holding stays while it ranks in the top 40.
- Rankings use closes up to the previous session. Fills use the next session's opening price with 0.1% slippage and Zerodha delivery charges. Taxes and dividends are excluded.
- Prices load outside market hours while Kite is connected. Results appear the day after each session, and missed sessions are caught up from history. A review reads one year of prices for every NSE stock, which can take about 20 minutes.

In a backtest from January 2020 to 13 November 2026, a version of this rule returned about 24% a year before tax, with a fall of about 40%. The NIFTY 50 returned 11.1% a year without dividends. The data left out stocks delisted before 2026, so the backtest is too favourable. The official NIFTY200 Momentum 30 index, a related rule, returned 15.4% a year over the same period.

## Zerodha Kite Connect readiness

The project contains a provider-neutral market-data boundary plus a Zerodha Kite implementation. Market data and broker execution are separate capabilities. Before obtaining Kite credentials, the **Market data** dashboard page reports `NOT_CONFIGURED` and makes no outbound request; broker routing remains locked by default.

When the Kite Connect app is active, add the supplied values only to the local `.env` file:

```bash
KITE_MARKET_DATA_ENABLED=false
KITE_API_KEY=your_api_key
KITE_API_SECRET=your_api_secret
```

Set this exact **Redirect URL** in the Kite Developer Console when you create or edit the app:

```text
http://127.0.0.1:8080/api/v1/integrations/zerodha/callback
```

The application implements the login URL, server-side request-token exchange, instrument-master sync, symbol search, and historical-candle contract. Open the **Market data** dashboard page, select **Connect Kite**, authenticate with Zerodha, and return to the local callback page. The access token is encrypted at rest with `KITE_SESSION_ENCRYPTION_KEY`; it is never returned by an API, displayed in the UI, or placed in frontend code. Zerodha access tokens expire daily, so repeat the login each trading day. Broker order routing remains disabled unless all live gates are deliberately enabled.

### Read-only market-data verification

After confirming that the session is connected, set the following in your local `.env` and restart the stack:

```bash
KITE_MARKET_DATA_ENABLED=true
```

Restarting clears the in-memory session, so use **Connect Kite** again. Then use the dashboard in this order:

1. **Sync NSE cash symbols** downloads the provider's instrument master and stores only `NSE` equity (`EQ`) instruments in PostgreSQL. This keeps the first live-data scope focused on the cash stocks the trading profile supports.
2. Search a stored symbol, select it, choose a date, and use **Fetch and evaluate**. The backend filters out the in-progress candle, then evaluates completed five-minute historical candles with the existing signal engine.

The verification endpoints are read-only:

| Endpoint | Purpose |
| --- | --- |
| `POST /api/v1/market-data/instruments/sync` | Download and persist NSE cash-equity symbols |
| `GET /api/v1/market-data/instruments?query=SBIN` | Search locally persisted symbols |
| `GET /api/v1/market-data/instruments?sector=BANKING` | Filter synced symbols by local sector classification |
| `GET /api/v1/market-data/historical-candles` | Fetch up to seven days of provider historical candles |

### Live watchlist alerts

After historical verification works, the backend supervisor prepares the user-saved default monitoring list at the start of each valid NSE session. In **Market → Watchlist**, add individual synced NSE symbols to the saved defaults or to the current session. The default list starts empty. When `KITE_MARKET_DATA_ENABLED=true`, it starts the monitor automatically as soon as today's Kite session is valid. The monitor uses Kite's read-only WebSocket feed, builds only *completed* five-minute candles, and then evaluates the same opening-range/VWAP/volume rules. A `WATCH_LONG` or `WATCH_SHORT` is first recorded locally and then passed through a separate live-execution verification layer; it is not an order unless every live gate passes.

All active rows expire at the market boundary. The database retains the default list for the next session. Session-only additions must be selected again for a later trading day. Restart an already running monitor to apply additions or removals to its live subscription. The live subscription capacity is configurable with `KITE_MAX_LIVE_INSTRUMENTS` and defaults to 50 total symbols. The feed reports connection, stale, and reconnecting states and will attempt reconnection while the current session remains valid. It stops automatically at the configured market boundary, on weekends/holidays, or when the Kite session expires. A manual stop suppresses same-day automatic restarts. After an application restart, complete the daily Kite login again; the server resumes automatically when the session and market window are valid.

#### Mobile watch notifications

On the production HTTPS site, sign in on your phone and open **Live Monitor → Watch notifications → Enable mobile push**. Allow notifications when prompted. New WATCH LONG and WATCH SHORT suggestions arrive while the site is closed, each with its entry range, stop-loss, and target. Unconfirmed scanner breakouts no longer send notifications. Use **Turn off mobile push** to remove the subscription from that device. On iPhone or iPad, open QuantPilot from the Home Screen to subscribe.

To activate delivery, configure the backend with `WATCH_PUSH_ENABLED=true`, a `WATCH_PUSH_SUBJECT` contact such as `mailto:ops@example.com`, and a stable URL-safe Base64 VAPID key pair in `WATCH_PUSH_PUBLIC_KEY` and `WATCH_PUSH_PRIVATE_KEY`. Generate the pair with the [Web Push library CLI](https://github.com/web-push-libs/webpush-java#usage) or an equivalent VAPID tool. Keep the private key in server secrets. Replacing the pair requires devices to enable mobile push again. The backend needs outbound HTTPS to the browser push services.

The [Android launcher](android/README.md) opens the same hosted frontend and uses the same Web Push settings.

Live monitoring and local watchlist endpoints

| Endpoint | Purpose |
| --- | --- |
| `POST /api/v1/live-market/watchlist` | Add a synced NSE symbol to the local watchlist |
| `GET /api/v1/live-market/watchlist` | View enabled watchlist entries |
| `DELETE /api/v1/live-market/watchlist/{instrumentToken}` | Disable a watchlist symbol |
| `GET /api/v1/live-market/watchlist/defaults` | List saved defaults, including outside market hours |
| `POST /api/v1/live-market/watchlist/defaults` | Save a synced NSE symbol as a default |
| `DELETE /api/v1/live-market/watchlist/defaults/{instrumentToken}` | Remove a saved default |
| `POST /api/v1/live-market/start` | Manually start/restart the WebSocket monitor |
| `POST /api/v1/live-market/stop` | Stop the monitor without affecting any broker account |
| `GET /api/v1/live-market/status` | Inspect the connection state and last received tick |
| `GET /api/v1/live-market/signals?symbol=SBIN&type=WATCH_LONG&limit=50` | Filter locally recorded completed-candle alerts |
| `GET /api/v1/live-market/candles` | View locally recorded completed candles and their evaluation, including `NO_TRADE` |

Scanner strategy settings are available through `GET` and `PUT /api/v1/scanner/config`. Runtime changes affect the current application run; environment variables remain the startup defaults.

The frontend uses same-origin `/api` requests. Nginx proxies them in Docker, and the Angular development server uses `frontend-angular/proxy.conf.json`.

## Paper-trade safety gate

`PaperTradeRiskGuard` blocks a proposed paper trade when it exceeds the user-supplied risk-to-stop, capital-allocation, daily-loss, or max-trades rule. The persisted paper-trade service applies the same controls transactionally and also enforces maximum open positions, cooldowns, duplicate-symbol prevention and the kill switch. It does not create or route broker orders.

## Phase 4 — controlled Kite order execution

The execution boundary supports regular Kite orders, status reconciliation, partial-fill states, cancellation, modification, idempotency, and durable execution events. Every live submission requires:

1. Trading profile mode `LIVE`.
2. Kill switch disabled.
3. `KITE_ORDER_ROUTING_ENABLED=true`.
4. A valid daily Kite session.
5. A positive expected entry price and stop price so the risk engine can validate quantity before the broker call.

Automated entries require a confirmed opening-range retest. A fresh, volume-qualified break starts a three-candle window for price to revisit the level and close firmly on the breakout side, aligned with VWAP. The same retest rule powers strategy replay and live paper comparison.

Signal Verification shows the retest stage and relevant prices. Monitor startup restores setup state from completed candles. Live candles drive entry decisions after startup.

Kite enforces a two-minute expiry on automated limit entries. During normal reconciliation, QuantPilot also requests cancellation of expired automated DAY entries that Kite still shows as working. Confirmed fills remain eligible for protective exits.

The execution request is stored before later reconciliation. Status polling updates the same row and appends an `execution_order_event` record for each observed state. A local deployment cannot receive Kite postbacks without a public HTTPS callback, so this release uses scheduled polling for tracked `PENDING`, `OPEN`, and `PARTIALLY_FILLED` orders.

Execution endpoints:

| Endpoint | Purpose |
| --- | --- |
| `POST /api/v1/execution/orders` | Submit a risk-checked order with `Idempotency-Key` |
| `GET /api/v1/execution/orders` | View locally tracked execution requests |
| `GET /api/v1/execution/orders/{orderId}` | Poll and persist one broker order status |
| `GET /api/v1/execution/orders/{orderId}/events` | View the persisted lifecycle and fill events |
| `POST /api/v1/execution/orders/reconcile` | Reconcile tracked open/partial orders |
| `DELETE /api/v1/execution/orders/{orderId}` | Request cancellation and persist the result |
| `PUT /api/v1/execution/orders/{orderId}` | Request modification and persist the result |
| `POST /api/v1/execution/orders/cancel-open` | Cancel tracked open/partial orders |

The order request must include `stopPrice` in addition to the broker fields. Kite `OPEN` orders with a non-zero fill are represented as `PARTIALLY_FILLED`, preserving the actual filled quantity and average price.

Example request shape (use only after the gates are deliberately enabled):

```json
{
  "symbol": "SBIN",
  "side": "BUY",
  "quantity": 1,
  "orderType": "LIMIT",
  "price": 1130,
  "triggerPrice": null,
  "product": "MIS",
  "exchange": "NSE",
  "validity": "DAY",
  "stopPrice": 1128
}
```

### Automated signal-to-order flow

The live monitor can hand completed `WATCH_LONG`/`WATCH_SHORT` signals to the same execution gate, but this is disabled by default:

```bash
AUTOMATED_EXECUTION_ENABLED=false
```

When deliberately enabled, automation still requires all of the following: `LIVE_EXECUTION_ENABLED=true`, `AUTOMATED_EXECUTION_ENABLED=true`, `KITE_MARKET_DATA_ENABLED=true`, `KITE_ORDER_ROUTING_ENABLED=true`, LIVE profile mode, a current Kite session, a valid NSE cash-session/new-entry window, a fresh completed candle, a disabled kill switch, valid entry/invalidation prices, available risk/capital, a daily trade/risk budget, cooldown availability, no active order or broker position for the symbol, and an available position slot. The default automated quantity cap is one share. Entries are also skipped when estimated round-trip charges exceed 25% of the planned risk. The signal is checked once by the live preflight and a second time against current broker positions and live reservations immediately before submission. Every rejection is written to the audit trail, and no automatic order is sent when any gate fails.

No symbol can receive more than eight exit orders in ten minutes. Further exits are held back until you verify the symbol in Kite.

After an entry receives a broker-confirmed fill, the reconciliation worker submits an `SL-M` protective order at the signal invalidation price and adjusts its quantity when a partial fill grows. If the protective order cannot be created or reconciled, the system attempts a broker square-off, enables the kill switch, and enters the uncertain-state circuit breaker. The configured 14:55 pending-order cancellation, 15:00 square-off, and 15:03 hard-flat deadline continue to run on the backend without a browser session.

If a broker call may have succeeded but the local persistence step fails, automation enters an uncertain-state circuit breaker and stops issuing further automatic orders until the application is restarted and the broker order list is manually reconciled.

Inspect the current gates with `GET /api/v1/automation/status` and `GET /api/v1/automation/preflight`. This release does not enable automatic routing by default and does not provide a remote toggle for it; changing the local environment and restarting is intentional.

## Phase 5 — kill switch and safety layer

The safety layer persists the automation uncertain-state circuit breaker, rejects idempotency-key reuse with a different payload, cancels tracked live open orders when the kill switch is enabled, and exposes `POST /api/v1/automation/recover` for reconciliation-based recovery. Audit events are available through `GET /api/v1/audit/events` and the **Audit log** screen. Recovery remains manual and requires broker status review; the system does not silently resume automation after an uncertain broker result.

## Phase 1 — paper-trade journal

The journal is a local audit trail, not a simulated broker fill. It records the lifecycle separately:

1. `INTENDED`: a risk-approved plan with the intended entry, stop and quantity.
2. `OPEN`: the user records the actual observed fill price and quantity.
3. `CLOSED`: the user records the actual exit, charges and exit reason; the service calculates gross and net P&L.
4. `CANCELLED`: an intended trade did not fill.

The service uses the saved profile to block a new intent when its risk exceeds the per-trade limit, when active risk plus realised loss would exceed the daily limit, when the trade-count limit is reached, or when the kill switch is on. A fill is checked again against the actual fill price because it can differ from the intended price.

| Endpoint | Purpose |
| --- | --- |
| `GET /api/v1/paper-trades` | Today’s journal entries |
| `GET /api/v1/paper-trades/summary` | Today’s P&L and remaining risk capacity |
| `GET /api/v1/paper-trades/report?tradeDate=YYYY-MM-DD` | Daily gross/net P&L, charges, win rate and slippage |
| `GET /api/v1/paper-trades/export?tradeDate=YYYY-MM-DD` | CSV export of the journal and realised results |
| `POST /api/v1/paper-trades` | Record a new intended trade |
| `POST /api/v1/paper-trades/{id}/fill` | Record the actual entry fill |
| `POST /api/v1/paper-trades/{id}/close` | Record actual exit, charges and P&L |
| `POST /api/v1/paper-trades/{id}/cancel` | Cancel an unfilled intent |
| `GET /api/v1/paper-trades/{id}/replay` | Read-only lifecycle replay for one trade |

These paper-journal endpoints cannot send broker orders. Live broker routing is isolated behind the separate execution endpoints and the explicit live gates described above.

## Security and deployment boundary

- `.env` is intentionally ignored by Git. Never commit a database password, broker API secret, access token or session token.
- The current build is a single-user, local system. Do not expose it through a public port-forward, cloud VM or home-router rule before user authentication, authorization, TLS, encrypted secrets and an operational backup/restore process are added.
- Live order placement remains disabled by default. The execution adapter requires the explicit profile, kill-switch, session, routing-flag and risk gates; it never bypasses the risk engine.

## Roadmap

1. Add a licensed market-data adapter and WebSocket candle aggregation.
2. Persist alerts and paper-trade outcomes for backtesting.
3. Add sector/index confirmation and a daily risk-limit dashboard.
4. Evaluate performance on out-of-sample data before considering any broker integration.

