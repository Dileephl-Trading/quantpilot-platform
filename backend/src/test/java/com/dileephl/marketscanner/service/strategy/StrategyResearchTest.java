package com.dileephl.marketscanner.service.strategy;

import static org.assertj.core.api.Assertions.assertThat;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.config.MarketSessionProperties;
import com.dileephl.marketscanner.config.ScannerProperties;
import com.dileephl.marketscanner.dto.StrategyResearchView.Request;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.model.TradingMode;
import com.dileephl.marketscanner.model.TradingProfile;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.strategy.StrategySignals.Candidate;
import com.dileephl.marketscanner.util.IntradayTradeEconomics;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

class StrategyResearchTest {
    private static final OffsetDateTime OPEN = OffsetDateTime.parse("2026-12-07T09:15:00+05:30");

    @Test
    void restoresAnAwaitingRetestAndKeepsAnEarlierConfirmationConsumed() {
        var settings = settings().scanner();
        var scanner = new SignalEngine(settings);
        var history = opening();
        var interval = Duration.ofMinutes(5);
        history.add(bar(5, "100.1", "101.2", "99.8", "101.1", 300));
        var restored = new OpeningRangeRetest();
        restored.restore("SBIN", history, OPEN, interval, settings.settings(), scanner);

        history.add(bar(6, "101", "101.2", "100.10", "100.90", 100));
        var confirmed =
                restored.evaluate(history, scanner.evaluate("SBIN", history), OPEN, 2, interval);
        assertThat(confirmed.stage()).isEqualTo(OpeningRangeRetest.Stage.CONFIRMED);
        assertThat(confirmed.setup().breakoutCandle()).isEqualTo(OPEN.plusMinutes(25));

        var restarted = new OpeningRangeRetest();
        restarted.restore("SBIN", history, OPEN, interval, settings.settings(), scanner);
        history.add(bar(7, "101", "101.2", "100.10", "100.90", 650));
        var alreadyConfirmed =
                restarted.evaluate(history, scanner.evaluate("SBIN", history), OPEN, 2, interval);
        assertThat(alreadyConfirmed.stage()).isEqualTo(OpeningRangeRetest.Stage.ALREADY_CONFIRMED);
    }

    @Test
    void distinguishesFreshContinuationAndConfirmedRetestFromAnAlreadyExtendedSignal() {
        var history = opening();
        var rules = new StrategySignals(settings(), new TimeMatchedVolume());

        history.add(bar(5, "100.1", "101.2", "99.8", "101.1", 300));
        assertThat(variants(rules.evaluate("SBIN", history)))
                .containsExactly(StrategyVariant.CURRENT_SCANNER, StrategyVariant.FRESH_BREAKOUT);

        history.add(bar(6, "101.1", "101.60", "101", "101.50", 650));
        assertThat(variants(rules.evaluate("SBIN", history)))
                .containsExactly(StrategyVariant.CURRENT_SCANNER);

        history.add(bar(7, "101", "101.2", "100.10", "100.90", 100));
        assertThat(variants(rules.evaluate("SBIN", history)))
                .containsExactly(StrategyVariant.CONFIRMED_RETEST, StrategyVariant.RETEST_STRUCTURE_STOP);
    }

    @Test
    void invalidatesTheRetestAfterClosingBackInsideTheRangeAndOnExpiry() {
        var insideHistory = opening();
        var inside = new StrategySignals(settings(), new TimeMatchedVolume());
        insideHistory.add(bar(5, "100.1", "101.2", "99.8", "101.1", 300));
        inside.evaluate("SBIN", insideHistory);
        insideHistory.add(bar(6, "100.8", "101", "99.5", "99.9", 100));
        inside.evaluate("SBIN", insideHistory);
        insideHistory.add(bar(7, "99.9", "100.8", "99.9", "100.75", 100));
        assertThat(variants(inside.evaluate("SBIN", insideHistory)))
                .doesNotContain(StrategyVariant.CONFIRMED_RETEST);

        var expiredHistory = opening();
        var expired = new StrategySignals(settings(), new TimeMatchedVolume());
        expiredHistory.add(bar(5, "100.1", "101.2", "99.8", "101.1", 300));
        expired.evaluate("SBIN", expiredHistory);
        for (int slot = 6; slot < 9; slot++) {
            expiredHistory.add(bar(slot, "101.1", "101.2", "101", "101.1", 100));
            expired.evaluate("SBIN", expiredHistory);
        }
        expiredHistory.add(bar(9, "100.4", "100.8", "100.1", "100.75", 100));
        assertThat(variants(expired.evaluate("SBIN", expiredHistory)))
                .doesNotContain(StrategyVariant.CONFIRMED_RETEST);
    }

    @Test
    void retestNeedsADirectionalCloseAndAnUnbrokenSequence() {
        var history = opening();
        var rules = new StrategySignals(settings(), new TimeMatchedVolume());
        history.add(bar(5, "100.1", "101.2", "99.8", "101.1", 300));
        rules.evaluate("SBIN", history);

        history.add(bar(6, "101.1", "101.2", "100.1", "100.25", 100));
        assertThat(variants(rules.evaluate("SBIN", history)))
                .doesNotContain(StrategyVariant.CONFIRMED_RETEST);

        history.add(bar(8, "100.5", "101.0", "100.1", "100.95", 100));
        assertThat(variants(rules.evaluate("SBIN", history)))
                .doesNotContain(StrategyVariant.CONFIRMED_RETEST);
    }

    @Test
    void ranksTheBestSectorCandidateUsingTheSameBatchAndPriorTimeMatchedVolume() {
        var volume = new TimeMatchedVolume();
        var first = bar(5, "100.1", "101.20", "99.8", "101.1", 300);
        var second = bar(5, "100.1", "101.95", "99.8", "101.8", 300);
        for (int day = 1; day <= 5; day++) {
            volume.record("SBIN", dated(first, -day, 90));
            volume.record("ICICIBANK", dated(second, -day, 90));
        }
        volume.record("SBIN", dated(first, 0, 5000));
        assertThat(volume.average("SBIN", first)).isEqualByComparingTo("90");

        StrategyDay day = new StrategyDay(settings(), volume);
        day.seed("SBIN", opening());
        day.seed("ICICIBANK", opening());
        var available = first.timestamp().plusMinutes(5);
        day.onCompletedBars(Map.of("SBIN", first, "ICICIBANK", second), available);
        day.onQuote("SBIN", available.plusSeconds(5), bd("101.05"), bd("101.08"));
        day.onQuote("ICICIBANK", available.plusSeconds(5), bd("101.72"), bd("101.76"));

        var ranked = day.book(StrategyVariant.SECTOR_RANKED);
        assertThat(ranked.candidates()).isEqualTo(2);
        assertThat(ranked.openPositions()).isEqualTo(1);
        assertThat(day.book(StrategyVariant.TIME_MATCHED_VOLUME).openPositions()).isEqualTo(2);
        day.onQuote("SBIN", available.plusSeconds(10), bd("99"), bd("99.02"));
        day.onQuote("ICICIBANK", available.plusSeconds(10), bd("99"), bd("99.02"));
        assertThat(ranked.trades())
                .extracting(StrategyBook.Trade::symbol)
                .containsExactly("ICICIBANK");
    }

    @Test
    void considersAFailedBreakoutOnlyWhenThereIsRoomBackToVwap() {
        var history = opening();
        var rules = new StrategySignals(settings(), new TimeMatchedVolume());
        history.add(bar(5, "99.3", "99.5", "98.8", "99", 100));
        history.add(bar(6, "99", "99.4", "98.8", "99", 100));
        history.add(bar(7, "99.9", "100.14", "99.75", "100.13", 180));
        rules.evaluate("SBIN", history);
        history.add(bar(8, "100.13", "100.14", "99.78", "99.97", 100));

        assertThat(rules.evaluate("SBIN", history))
                .singleElement()
                .satisfies(
                        candidate -> {
                            assertThat(candidate.variant())
                                    .isEqualTo(StrategyVariant.FAILED_BREAKOUT_REVERSAL);
                            assertThat(candidate.side()).isEqualTo(OrderSide.SELL);
                            assertThat(candidate.target()).isLessThan(candidate.limit());
                            assertThat(candidate.stop()).isEqualByComparingTo("100.14");
                        });
    }

    @Test
    void appliesQuoteTimingEntryExpiryConservativeIntraminuteExitsAndCharges() {
        var book = new StrategyBook(StrategyVariant.FRESH_BREAKOUT, settings());
        var signalTime = OPEN.plusMinutes(32);
        var signal =
                new Candidate(
                        StrategyVariant.FRESH_BREAKOUT,
                        "SBIN",
                        "BANKING",
                        OrderSide.BUY,
                        signalTime,
                        bd("100"),
                        bd("99"),
                        null,
                        bd("2"),
                        bd("2"),
                        bd("0.01"));
        book.offer(signal, signalTime);
        book.onOpen("SBIN", signalTime, bd("99.90"), bd("99.90"));
        assertThat(book.openPositions()).isZero();
        book.onOpen("SBIN", signalTime.plusMinutes(1), bd("99.90"), bd("99.90"));
        assertThat(book.openPositions()).isOne();
        book.onIntraminute(
                "SBIN",
                new Candle(
                        signalTime.plusMinutes(1),
                        bd("99.90"),
                        bd("105"),
                        bd("98"),
                        bd("100"),
                        500));
        var trade = book.trades().getFirst();
        assertThat(trade.reason()).isEqualTo("STOP");
        assertThat(trade.netPnl()).isLessThan(trade.grossPnl());
        var metrics = new StrategyMetrics();
        metrics.add(book);
        assertThat(metrics.view().winningTradesPnl()).isZero();
        assertThat(metrics.view().losingTradesPnl()).isEqualByComparingTo(metrics.view().netPnl());
        assertThat(metrics.view().losingTradesPnl()).isNegative();

        var expired = new StrategyBook(StrategyVariant.FRESH_BREAKOUT, settings());
        expired.offer(signal, signalTime);
        expired.onOpen("SBIN", signalTime.plusMinutes(2), bd("99.90"), bd("99.90"));
        assertThat(expired.openPositions()).isZero();
    }

    @Test
    void splitsDevelopmentAndValidationByCompletedSession() {
        LocalDate start = OPEN.toLocalDate();
        var request =
                new Request(List.of("SBIN"), start, start.plusDays(1), start.plusDays(1), bd("1"));
        var replay = new StrategyReplay(request, settings());
        var minutes = new ArrayList<Candle>();
        for (int day = 0; day <= 1; day++) {
            for (var candle : opening()) {
                for (int i = 0; i < 5; i++) {
                    minutes.add(
                            new Candle(
                                    candle.timestamp().plusDays(day).plusMinutes(i),
                                    candle.open(),
                                    candle.high(),
                                    candle.low(),
                                    candle.close(),
                                    candle.volume() / 5));
                }
            }
            var breakout = bar(5, "100.1", "101.2", "99.8", "101.1", 300);
            for (int i = 0; i < 5; i++) {
                minutes.add(
                        new Candle(
                                breakout.timestamp().plusDays(day).plusMinutes(i),
                                breakout.open(),
                                breakout.high(),
                                breakout.low(),
                                breakout.close(),
                                60));
            }
            var entry = OPEN.plusDays(day).plusMinutes(31);
            minutes.add(
                    new Candle(entry, bd("100.90"), bd("103.4"), bd("100.85"), bd("103.3"), 1000));
        }
        replay.acceptChunk(Map.of("SBIN", minutes));
        var result = replay.report().strategies().getFirst();
        assertThat(result.development().sessions()).isEqualTo(1);
        assertThat(result.validation().sessions()).isEqualTo(1);
        assertThat(result.development().trades()).isEqualTo(1);
        assertThat(result.validation().trades()).isEqualTo(1);
        assertThat(result.validation().netPnl()).isPositive();
        assertThat(result.fullRange().sessions()).isEqualTo(2);
        assertThat(result.fullRange().trades()).isEqualTo(2);
        assertThat(result.fullRange().netPnl()).isEqualByComparingTo(
                result.development().netPnl().add(result.validation().netPnl()));
        assertThat(result.fullRange().winningTradesPnl()).isEqualByComparingTo(result.fullRange().netPnl());
        assertThat(result.fullRange().losingTradesPnl()).isZero();
        assertThat(replay.report().missingMinuteBars()).isPositive();

        var singleDay = new StrategyReplay(new Request(List.of("SBIN"), start, start, null, bd("1")), settings());
        singleDay.acceptChunk(Map.of("SBIN", minutes));
        var singleDayResult = singleDay.report().strategies().getFirst();
        assertThat(singleDayResult.fullRange().sessions()).isOne();
        assertThat(singleDayResult.fullRange().netPnl()).isEqualByComparingTo(result.development().netPnl());
        assertThat(singleDayResult.validation().sessions()).isZero();
    }

    @Test
    void channelBreakoutUsesOnlyPreviousBarsAndWaitsForTheSignalBarToComplete() {
        var history = opening();
        for (int slot = 5; slot < 12; slot++) {
            history.add(bar(slot, "100", "100.5", "99.5", "100", 100));
        }
        var rules = new StrategySignals(settings(), new TimeMatchedVolume());
        assertThat(variants(rules.evaluate("SBIN", history)))
                .doesNotContain(StrategyVariant.DONCHIAN_BREAKOUT);

        history.add(bar(12, "100", "103", "99.75", "102.5", 250));
        assertThat(rules.evaluate("SBIN", history).stream()
                .filter(candidate -> candidate.variant() == StrategyVariant.DONCHIAN_BREAKOUT)
                .toList()).singleElement().satisfies(candidate -> {
                    assertThat(candidate.side()).isEqualTo(OrderSide.BUY);
                    assertThat(candidate.at()).isEqualTo(OPEN.plusMinutes(65));
                    assertThat(candidate.stop()).isEqualByComparingTo("99.5");
                });

        history.remove(10);
        assertThat(variants(rules.evaluate("SBIN", history)))
                .doesNotContain(StrategyVariant.DONCHIAN_BREAKOUT);
    }

    @Test
    void firstFiveMinuteBreakoutRanksOnlyAtTheOpenAndUsesTheSameFillRules() {
        var start = OPEN.toLocalDate();
        var symbols = List.of("A", "B", "C", "D", "E", "F", "INCOMPLETE");
        var replay = new StrategyReplay(new Request(symbols, start, start, null, bd("1")), settings());
        var history = new LinkedHashMap<String, List<Candle>>();
        for (int i = 0; i < symbols.size(); i++) {
            String symbol = symbols.get(i);
            var candles = new ArrayList<Candle>();
            for (int previous = symbol.equals("INCOMPLETE") ? 13 : 14; previous >= 1; previous--) {
                for (int minute = 0; minute < 5; minute++) {
                    candles.add(new Candle(OPEN.minusDays(previous).plusMinutes(minute),
                            bd("99"), bd("100"), bd("98"), bd("99.9"), 100));
                }
            }
            for (int minute = 0; minute < 5; minute++) {
                candles.add(new Candle(OPEN.plusMinutes(minute),
                        bd("99"), bd("100"), bd("98"), bd("99.9"), 100 + i * 100L));
            }
            // The lowest-ranked name breaks out first and hits the stop in the same minute.
            // The highest-ranked name crosses later with a gap and reaches its target.
            if (i == 0) {
                candles.add(new Candle(OPEN.plusMinutes(15), bd("99.9"), bd("105"),
                        bd("97"), bd("100"), 20000));
            } else if (i == 5 || i == 6) {
                candles.add(new Candle(OPEN.plusMinutes(16), bd("101"), bd("108"),
                        bd("100"), bd("107"), 100));
            }
            history.put(symbol, candles);
        }
        replay.acceptChunk(history);
        var results = replay.report().strategies();
        var unranked = results.stream().filter(row -> row.strategy() == StrategyVariant.FIVE_MINUTE_OPENING_BREAKOUT)
                .findFirst().orElseThrow().fullRange();
        var ranked = results.stream().filter(row -> row.strategy() == StrategyVariant.OPENING_VOLUME_RANKED_BREAKOUT)
                .findFirst().orElseThrow().fullRange();

        assertThat(unranked.candidates()).isEqualTo(6);
        assertThat(ranked.candidates()).isEqualTo(5);
        assertThat(unranked.trades()).isEqualTo(2);
        assertThat(unranked.losingTradesPnl()).isNegative();
        assertThat(ranked.trades()).isOne();
        assertThat(ranked.netPnl()).isPositive();
        assertThat(ranked.netPnl()).isEqualByComparingTo(unranked.winningTradesPnl());
    }

    @Test
    void openingBreakoutUsesTheAdverseGapPriceAndObeysTheEntryWindow() {
        var book = new StrategyBook(StrategyVariant.FIVE_MINUTE_OPENING_BREAKOUT, settings());
        var ready = OPEN.plusMinutes(5);
        var start = OPEN.plusMinutes(15);
        book.offer(new Candidate(StrategyVariant.FIVE_MINUTE_OPENING_BREAKOUT, "SBIN", "BANK",
                OrderSide.SELL, ready, bd("100"), bd("102"), null, null, bd("2"), BigDecimal.ZERO), ready);

        book.onOpen("SBIN", ready, bd("99"), bd("99"));
        assertThat(book.openPositions()).isZero();
        book.onOpen("SBIN", start, bd("98"), bd("98"));
        book.onIntraminute("SBIN", new Candle(start, bd("98"), bd("103"), bd("89"), bd("94"), 300));

        assertThat(book.trades()).singleElement().satisfies(trade -> {
            assertThat(trade.enteredAt()).isEqualTo(start);
            assertThat(trade.entry()).isEqualByComparingTo("97.9902");
            assertThat(trade.exit()).isEqualByComparingTo("102.0102");
            assertThat(trade.reason()).isEqualTo("STOP");
        });
    }

    @Test
    void relativeStrengthNeedsACompleteWatchlistWindowAndPriorSameSlotVolume() {
        var time = OPEN.plusMinutes(5);
        var histories = comparableHistories(time);
        var trend = histories.get("INFY");
        var latest = new Candle(time.plusMinutes(10), bd("100.25"), bd("100.85"),
                bd("100.20"), bd("100.80"), 180);
        trend.set(2, latest);
        var volume = new TimeMatchedVolume();
        var signals = new ShortHorizonSignals(volume);
        var decision = time.plusMinutes(15);
        assertThat(signals.evaluate(latestBars(histories), histories, decision)).isEmpty();

        for (int days = 1; days <= 14; days++) {
            volume.record("INFY", dated(latest, -days, 100));
        }
        var matches = signals.evaluate(latestBars(histories), histories, decision);
        assertThat(matches).singleElement().satisfies(candidate -> {
            assertThat(candidate.variant()).isEqualTo(StrategyVariant.RELATIVE_STRENGTH_CONTINUATION);
            assertThat(candidate.symbol()).isEqualTo("INFY");
            assertThat(candidate.side()).isEqualTo(OrderSide.BUY);
            assertThat(candidate.at()).isEqualTo(decision);
            assertThat(candidate.volumeRatio()).isEqualByComparingTo("1.8");
        });

        histories.remove("RELIANCE");
        assertThat(signals.evaluate(latestBars(histories), histories, decision)).isEmpty();
    }

    @Test
    void priceShockWaitsForTheNextBarAndSkipsAnAlreadyReachedMidpoint() {
        var time = OPEN.plusMinutes(15);
        var histories = comparableHistories(time);
        var shocked = histories.get("INFY");
        shocked.set(2, new Candle(time.plusMinutes(10), bd("100.50"), bd("101.30"),
                bd("100.45"), bd("101.20"), 300));
        var shockDecision = time.plusMinutes(15);
        var signals = new ShortHorizonSignals(new TimeMatchedVolume());
        var control = new ShortHorizonSignals(new TimeMatchedVolume());
        assertThat(signals.evaluate(latestBars(histories), histories, shockDecision)).isEmpty();
        assertThat(control.evaluate(latestBars(histories), histories, shockDecision)).isEmpty();

        shocked.add(new Candle(shockDecision, bd("101.20"), bd("101.25"),
                bd("100.70"), bd("100.85"), 180));
        var confirmed = signals.evaluate(latestBars(histories), histories, shockDecision.plusMinutes(5));
        assertThat(confirmed).singleElement().satisfies(candidate -> {
            assertThat(candidate.variant()).isEqualTo(StrategyVariant.PRICE_SHOCK_REVERSAL);
            assertThat(candidate.side()).isEqualTo(OrderSide.SELL);
            assertThat(candidate.at()).isEqualTo(shockDecision.plusMinutes(5));
            assertThat(candidate.stop()).isEqualByComparingTo("101.30");
            assertThat(candidate.target()).isEqualByComparingTo("100.60");
        });

        shocked.set(3, new Candle(shockDecision, bd("101.20"), bd("101.25"),
                bd("100.60"), bd("100.85"), 180));
        assertThat(control.evaluate(latestBars(histories), histories, shockDecision.plusMinutes(5)))
                .isEmpty();
    }

    @Test
    void shortHorizonSignalUsesTheNextMarketOpenAndExitsAfterItsHoldingWindow() {
        var variant = StrategyVariant.RELATIVE_STRENGTH_CONTINUATION;
        var book = new StrategyBook(variant, settings());
        var decision = OPEN.plusMinutes(25);
        book.offer(new Candidate(variant, "INFY", "IT", OrderSide.BUY,
                decision, bd("100.80"), bd("99.50"), null, null, bd("1.5"), bd("0.007")), decision);

        var price = bd("101.25");
        book.onShortHorizonOpen(Map.of("INFY", new Candle(decision, price, price, price, price, 100)), decision);
        assertThat(book.openPositions()).isZero();
        var fill = decision.plusMinutes(1);
        book.onShortHorizonOpen(Map.of("INFY", new Candle(fill, price, price, price, price, 100)), fill);
        assertThat(book.openPositions()).isOne();

        var exit = fill.plusMinutes(30);
        book.onShortHorizonOpen(Map.of("INFY", new Candle(exit, price, price, price, price, 100)), exit);
        assertThat(book.trades()).singleElement().satisfies(trade -> {
            assertThat(trade.enteredAt()).isEqualTo(fill);
            assertThat(trade.entry()).isEqualByComparingTo("101.260125");
            assertThat(trade.exit()).isEqualByComparingTo("101.239875");
            assertThat(trade.reason()).isEqualTo("TIME_EXIT");
            assertThat(trade.netPnl()).isNegative();
        });
    }

    private Map<String, List<Candle>> comparableHistories(OffsetDateTime from) {
        Map<String, List<Candle>> histories = new LinkedHashMap<>();
        for (String symbol : List.of("INFY", "TCS", "SBIN", "AXISBANK", "RELIANCE")) {
            var price = bd("100");
            var bars = new ArrayList<Candle>();
            for (int i = 0; i < 3; i++) {
                bars.add(new Candle(from.plusMinutes(5L * i), price, price, price, price, 100));
            }
            histories.put(symbol, bars);
        }
        return histories;
    }

    private Map<String, Candle> latestBars(Map<String, List<Candle>> histories) {
        Map<String, Candle> bars = new LinkedHashMap<>();
        histories.forEach((symbol, candles) -> bars.put(symbol, candles.getLast()));
        return bars;
    }

    @Test
    void cancelsTheRetestWhenTheWickCrossesTheFrozenCap() {
        var settings = settings().scanner();
        var scanner = new SignalEngine(settings);
        var history = opening();
        var retests = new OpeningRangeRetest();
        var interval = Duration.ofMinutes(5);
        history.add(bar(5, "100.1", "101.2", "99.8", "101.1", 300));
        var started = retests.evaluate(history, scanner.evaluate("SBIN", history), OPEN, 2, interval);
        BigDecimal cap = started.setup().entryCap();

        history.add(bar(6, "101.1", cap.add(bd("0.1")).toPlainString(),
                "100.1", "100.9", 100));
        var rejected = retests.evaluate(history, scanner.evaluate("SBIN", history), OPEN, 2, interval);
        assertThat(rejected.stage()).isEqualTo(OpeningRangeRetest.Stage.TOO_EXTENDED);
        assertThat(rejected.setup().entryCap()).isEqualByComparingTo(cap);

        history.add(bar(7, "100.9", "101.2", "100.1", "100.9", 100));
        assertThat(retests.evaluate(history, scanner.evaluate("SBIN", history), OPEN, 2, interval)
                        .stage())
                .isEqualTo(OpeningRangeRetest.Stage.NO_FRESH_BREAKOUT);
    }

    @Test
    void appliesTheRupeeFloorToStopDistanceAndNetReward() {
        assertThat(IntradayTradeEconomics.entryBlock(
                bd("404.85"), bd("405.15"), bd("404.25"), OrderSide.SELL, 1))
                .hasValueSatisfying(reason -> assertThat(reason).contains("stop distance"));
        assertThat(IntradayTradeEconomics.entryBlock(
                bd("100"), bd("99"), bd("101"), OrderSide.BUY, 1))
                .hasValueSatisfying(reason -> assertThat(reason).contains("net target reward"));
        assertThat(IntradayTradeEconomics.entryBlock(
                bd("100"), bd("99"), bd("102"), OrderSide.BUY, 1)).isEmpty();
    }

    @Test
    void vwapPullbackUsesThePriorSwingTargetAndSkipsAnEntryAfterPriceReachesIt() {
        var history = opening();
        history.add(bar(5, "99.5", "100.4", "98.8", "100", 100));
        history.add(bar(6, "100", "104", "99.8", "103", 100));
        history.add(bar(7, "100.4", "100.9", "99.85", "100.70", 100));
        history.add(bar(8, "100.8", "102.30", "100.8", "102.05", 100));
        var rules = new StrategySignals(settings(), new TimeMatchedVolume());

        assertThat(rules.evaluate("SBIN", history).stream()
                        .filter(candidate -> candidate.variant() == StrategyVariant.VWAP_PULLBACK)
                        .toList()).singleElement().satisfies(candidate -> {
                    assertThat(candidate.stop()).isLessThan(bd("99.85"));
                    assertThat(candidate.target()).isEqualByComparingTo("104");
                    assertThat(candidate.limit()).isEqualByComparingTo("102.05");
                });

        history.set(8, bar(8, "100.8", "104.00", "100.8", "102.05", 100));
        assertThat(variants(rules.evaluate("SBIN", history)))
                .doesNotContain(StrategyVariant.VWAP_PULLBACK);
    }

    @Test
    void blocksAStopThatIsTooCloseToCoverCharges() {
        assertThat(IntradayTradeEconomics.entryBlock(
                bd("11996"), bd("11975"), bd("12038"), OrderSide.BUY, 16))
                .hasValueSatisfying(reason -> assertThat(reason).contains("25% of the planned risk"));
        assertThat(IntradayTradeEconomics.entryBlock(
                bd("11996"), bd("11936"), bd("12116"), OrderSide.BUY, 16)).isEmpty();
    }

    @Test
    void workingLimitFillsAtItsPriceAndIgnoresAnEarlierFavourableExtreme() {
        var variant = StrategyVariant.FRESH_BREAKOUT;
        var at = OPEN.plusMinutes(30);
        var signal = new Candidate(variant, "SBIN", "BANKING", OrderSide.BUY, at,
                bd("100"), bd("99"), null, bd("2"), bd("2"), bd("0.01"));
        var book = new StrategyBook(variant, settings());
        book.offer(signal, at);
        var touched = new Candle(at, bd("100.5"), bd("103"), bd("100"), bd("100.2"), 500);
        book.onLimitWithinMinute("SBIN", touched);
        assertThat(book.openPositions()).isZero();

        var minute = new Candle(at.plusMinutes(1), bd("100.5"), bd("103"), bd("99.5"), bd("100.2"), 500);
        book.onLimitWithinMinute("SBIN", minute);
        book.onIntraminute("SBIN", minute);
        assertThat(book.openPositions()).isOne();

        book.onIntraminute("SBIN",
                new Candle(at.plusMinutes(2), bd("100.2"), bd("103"), bd("100"), bd("102.5"), 500));
        assertThat(book.trades()).singleElement().satisfies(trade -> {
            assertThat(trade.entry()).isEqualByComparingTo("100");
            assertThat(trade.reason()).isEqualTo("TARGET");
        });

        var expired = new StrategyBook(variant, settings());
        expired.offer(signal, at);
        expired.onLimitWithinMinute("SBIN",
                new Candle(at.plusMinutes(2), bd("100.5"), bd("101"), bd("99.5"), bd("100"), 500));
        assertThat(expired.openPositions()).isZero();
    }

    @Test
    void structureStopSitsBeyondAConfirmationCandleThatTradedThroughTheLevel() {
        var history = opening();
        var rules = new StrategySignals(settings(), new TimeMatchedVolume());
        history.add(bar(5, "100.1", "101.2", "99.8", "101.1", 300));
        rules.evaluate("SBIN", history);
        history.add(bar(6, "101", "101.2", "99.90", "100.90", 100));
        var stops = rules.evaluate("SBIN", history).stream()
                .collect(java.util.stream.Collectors.toMap(Candidate::variant, Candidate::stop));

        assertThat(stops.get(StrategyVariant.CONFIRMED_RETEST)).isEqualByComparingTo("100");
        assertThat(stops.get(StrategyVariant.RETEST_STRUCTURE_STOP)).isLessThan(bd("99.90"));
    }

    private List<StrategyVariant> variants(List<Candidate> candidates) {
        return candidates.stream().map(Candidate::variant).toList();
    }

    @Test
    void riskBasedQuantityUsesTheCalculatedSizeInLiveSizingAndPaperFills() {
        var automation = new AutomatedExecutionProperties();
        automation.setMaxOrderQuantity(1);
        assertThat(automation.sizeOrder(12)).isOne();

        var time = OPEN.plusMinutes(35);
        var variant = StrategyVariant.FRESH_BREAKOUT;
        var candidate = new Candidate(
                variant, "SBIN", "BANKING", OrderSide.BUY, time,
                bd("100"), bd("99"), null, bd("2"), bd("2"), bd("0.01"));
        var capped = new StrategyBook(variant, settings(automation));

        automation.setQuantityMode(AutomatedExecutionProperties.QuantityMode.RISK_BASED);
        automation.validate();
        assertThat(automation.sizeOrder(12)).isEqualTo(12);
        assertThat(automation.sizeOrder(0)).isZero();
        var riskBased = new StrategyBook(variant, settings(automation));

        for (var book : List.of(capped, riskBased)) {
            book.offer(candidate, time);
            book.onOpen("SBIN", time.plusSeconds(10), bd("99.90"), bd("99.90"));
            book.onOpen("SBIN", time.with(settings().squareOff()), bd("99.90"), bd("99.90"));
        }

        assertThat(capped.trades().getFirst().quantity()).isOne();
        assertThat(riskBased.trades().getFirst().quantity()).isGreaterThan(1);
    }

    private StrategyResearchParameters settings() {
        var automation = new AutomatedExecutionProperties();
        automation.setMaxOrderQuantity(10);
        return settings(automation);
    }

    private StrategyResearchParameters settings(AutomatedExecutionProperties automation) {
        ScannerProperties scanner = new ScannerProperties();
        scanner.setOpeningRangeCandles(2);
        scanner.setVolumeLookback(2);
        scanner.setMinimumCandles(5);
        var session = new MarketSessionProperties();
        session.setNewEntryStart(LocalTime.of(9, 30));
        var profile =
                new TradingProfile(
                        TradingMode.PAPER,
                        "KITE",
                        "NSE",
                        "CASH",
                        "MIS",
                        bd("100000"),
                        bd("100"),
                        bd("1000"),
                        30,
                        10,
                        0,
                        false);
        return StrategyResearchParameters.snapshot(scanner, session, automation, profile, bd("1"));
    }

    private List<Candle> opening() {
        return new ArrayList<>(
                List.of(
                        bar(0, "99.25", "100", "98", "99.6", 100),
                        bar(1, "99.50", "99.90", "99", "99.8", 100),
                        bar(2, "99.80", "100", "99", "99.2", 100),
                        bar(3, "99.20", "99.70", "98.8", "99.3", 100),
                        bar(4, "99.30", "99.80", "98.9", "99.5", 100)));
    }

    private Candle bar(int slot, String open, String high, String low, String close, long volume) {
        return new Candle(
                OPEN.plusMinutes(5L * slot), bd(open), bd(high), bd(low), bd(close), volume);
    }

    private Candle dated(Candle candle, int days, long volume) {
        return new Candle(
                candle.timestamp().plusDays(days),
                candle.open(),
                candle.high(),
                candle.low(),
                candle.close(),
                volume);
    }

    private BigDecimal bd(String value) {
        return new BigDecimal(value);
    }
}
