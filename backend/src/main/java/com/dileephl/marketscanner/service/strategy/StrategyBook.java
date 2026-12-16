package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.strategy.StrategySignals.Candidate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class StrategyBook {
    private static final BigDecimal BROKERAGE_RATE = new BigDecimal("0.0003");
    private static final BigDecimal BROKERAGE_CAP = new BigDecimal("20");
    private static final BigDecimal EXCHANGE_AND_SEBI_RATE = new BigDecimal("0.0000317");
    private static final BigDecimal GST_MULTIPLIER = new BigDecimal("1.18");
    private static final BigDecimal STAMP_RATE = new BigDecimal("0.00003");
    private static final BigDecimal STT_RATE = new BigDecimal("0.00025");

    private static final BigDecimal MIN_RETEST_DISTANCE_RATIO = new BigDecimal("0.5");

    private final StrategyVariant variant;
    private final StrategyResearchParameters settings;
    private final Map<String, QueuedEntry> pending = new LinkedHashMap<>();
    private final Map<String, Position> positions = new LinkedHashMap<>();
    private final List<Trade> closed = new ArrayList<>();
    private BigDecimal netPnl = BigDecimal.ZERO;
    private OffsetDateTime lastEntry;
    private int candidateCount;
    private int submissions;

    StrategyBook(StrategyVariant variant, StrategyResearchParameters settings) {
        this.variant = variant;
        this.settings = settings;
    }

    void offer(Candidate candidate, OffsetDateTime availableAt) {
        if (!entryWindow(availableAt)) return;
        candidateCount++;
        if (!available(candidate.symbol())) return;
        if (baseline()) {
            if (!capacity(availableAt, true)) return;
            lastEntry = availableAt;
            submissions++;
        }
        OffsetDateTime expiry =
                baseline()
                        ? availableAt
                                .toLocalDate()
                                .atTime(settings.cancelPending())
                                .atZone(settings.zone())
                                .toOffsetDateTime()
                        : openingBreakout()
                                ? availableAt.toLocalDate().atTime(settings.entryCutoff())
                                        .atZone(settings.zone()).toOffsetDateTime()
                                : availableAt.plus(AutomatedExecutionProperties.ENTRY_LIFETIME);
        pending.put(candidate.symbol(), new QueuedEntry(candidate, availableAt, expiry));
    }

    void omitCandidate(OffsetDateTime time) {
        if (entryWindow(time)) candidateCount++;
    }

    boolean available(String symbol) {
        return !positions.containsKey(symbol) && !pending.containsKey(symbol);
    }

    void expire(OffsetDateTime time) {
        pending.values().removeIf(entry -> !time.isBefore(entry.expiry()));
    }

    void onOpen(String symbol, OffsetDateTime time, BigDecimal bid, BigDecimal ask) {
        var position = positions.get(symbol);
        if (position != null) {
            BigDecimal exit = position.side() == OrderSide.BUY ? bid : ask;
            if (!time.toLocalTime().isBefore(settings.squareOff())) {
                close(position, time, adverse(exit, opposite(position.side())), "SQUARE_OFF");
            } else if (stopHit(position, exit)) {
                close(position, time, adverse(exit, opposite(position.side())), "STOP");
            } else if (targetHit(position, exit)) {
                close(position, time, position.target(), "TARGET");
            }
        }

        fillPending(symbol, time, bid, ask);
    }

    private void fillPending(String symbol, OffsetDateTime time, BigDecimal bid, BigDecimal ask) {
        var entry = pending.get(symbol);
        if (entry == null || !time.isBefore(entry.expiry())) return;
        if (openingBreakout() ? time.isBefore(entry.availableAt()) : !time.isAfter(entry.availableAt()))
            return;
        Candidate candidate = entry.candidate();
        BigDecimal entryPrice =
                adverse(candidate.side() == OrderSide.BUY ? ask : bid, candidate.side());
        BigDecimal marketExit = candidate.side() == OrderSide.BUY ? bid : ask;

        if (!openingBreakout() && !validSide(candidate, marketExit)) {
            pending.remove(symbol);
            return;
        }
        if (!baseline() && (!entryWindow(time) || !capacity(time, false))) return;
        BigDecimal stop = candidate.stop();
        if (openingBreakout()) {
            BigDecimal observedPrice = candidate.side() == OrderSide.BUY ? ask : bid;
            if (!breakoutTriggered(candidate, observedPrice)) return;
            stop = entryPrice.add(candidate.stop().subtract(candidate.limit()));
        } else if (!crossesLimit(candidate, entryPrice)) {
            return;
        }
        BigDecimal nominalRisk = entryPrice.subtract(stop).abs();
        if (candidate.maxDistance() != null
                && (nominalRisk.compareTo(candidate.maxDistance()) > 0
                        || ask.subtract(bid).multiply(BigDecimal.valueOf(4)).compareTo(nominalRisk)
                                > 0)) return;

        if (variant == StrategyVariant.FILTERED_RETEST
                && nominalRisk.compareTo(candidate.maxDistance().multiply(MIN_RETEST_DISTANCE_RATIO))
                        < 0) return;

        BigDecimal expectedStop = adverse(stop, opposite(candidate.side()));
        BigDecimal lossPerShare =
                entryPrice
                        .subtract(expectedStop)
                        .abs()
                        .add(charges(entryPrice, expectedStop, candidate.side(), 1));
        long quantity = quantity(entryPrice, lossPerShare);
        if (quantity <= 0) return;
        BigDecimal reward = nominalRisk.multiply(settings.targetMultiple());
        BigDecimal target =
                openingBreakout()
                        ? null
                        : candidate.target() != null
                                ? candidate.target()
                                : candidate.side() == OrderSide.BUY
                                        ? entryPrice.add(reward)
                                        : entryPrice.subtract(reward);
        if (target != null && (target.signum() <= 0
                || (candidate.side() == OrderSide.BUY && target.compareTo(entryPrice) <= 0)
                || (candidate.side() == OrderSide.SELL && target.compareTo(entryPrice) >= 0))) {
            pending.remove(symbol);
            return;
        }
        if (variant == StrategyVariant.FILTERED_RETEST
                && !coversNetRisk(candidate, entryPrice, expectedStop, target, quantity)) return;

        positions.put(
                symbol,
                new Position(
                        symbol,
                        candidate.sector(),
                        candidate.side(),
                        time,
                        entryPrice,
                        stop,
                        target,
                        quantity,
                        lossPerShare.multiply(BigDecimal.valueOf(quantity))));
        pending.remove(symbol);
        if (!baseline()) {
            lastEntry = time;
            submissions++;
        }
    }

    void onIntraminute(String symbol, Candle minute) {
        Position position = positions.get(symbol);
        if (position == null && openingBreakout()) {
            var entry = pending.get(symbol);
            if (entry != null) {
                Candidate candidate = entry.candidate();
                BigDecimal extreme = candidate.side() == OrderSide.BUY ? minute.high() : minute.low();
                if (breakoutTriggered(candidate, extreme)) {
                    BigDecimal trigger = candidate.limit();
                    fillPending(symbol, minute.timestamp(), trigger, trigger);
                    position = positions.get(symbol);
                }
            }
        }
        if (position == null) return;
        boolean longPosition = position.side() == OrderSide.BUY;
        OffsetDateTime end = minute.timestamp().plusMinutes(1);
        // With unknown intraminute ordering, book the stop first.
        if (stopHit(position, longPosition ? minute.low() : minute.high())) {
            close(position, end, adverse(position.stop(), opposite(position.side())), "STOP");
        } else if (targetHit(
                position,
                adverse(longPosition ? minute.high() : minute.low(), opposite(position.side())))) {
            close(position, end, position.target(), "TARGET");
        }
    }

    void finish(Map<String, Candle> lastMinutes) {
        for (Position position : List.copyOf(positions.values())) {
            Candle last = lastMinutes.get(position.symbol());
            close(
                    position,
                    last.timestamp().plusMinutes(1),
                    adverse(last.close(), opposite(position.side())),
                    "DATA_ENDED");
        }
        pending.clear();
    }

    private long quantity(BigDecimal price, BigDecimal lossPerShare) {
        BigDecimal committedCapital = BigDecimal.ZERO;
        BigDecimal committedRisk = BigDecimal.ZERO;
        for (Position position : positions.values()) {
            committedCapital =
                    committedCapital.add(
                            position.entry().multiply(BigDecimal.valueOf(position.quantity())));
            committedRisk = committedRisk.add(position.risk());
        }
        var profile = settings.profile();
        BigDecimal capital =
                profile.allocatedCapital().subtract(committedCapital).max(BigDecimal.ZERO);
        BigDecimal risk =
                profile.maxDailyLoss()
                        .add(netPnl.min(BigDecimal.ZERO))
                        .subtract(committedRisk)
                        .min(profile.maxLossPerTrade())
                        .max(BigDecimal.ZERO);
        BigDecimal units =
                risk.divide(lossPerShare, 0, RoundingMode.DOWN)
                        .min(capital.divide(price, 0, RoundingMode.DOWN))
                        .min(BigDecimal.valueOf(settings.maxQuantity()));
        return units.longValueExact();
    }

    private boolean baseline() {
        return variant == StrategyVariant.CURRENT_SCANNER;
    }

    private boolean openingBreakout() {
        return variant == StrategyVariant.FIVE_MINUTE_OPENING_BREAKOUT;
    }

    private boolean breakoutTriggered(Candidate candidate, BigDecimal price) {
        return candidate.side() == OrderSide.BUY
                ? price.compareTo(candidate.limit()) >= 0
                : price.compareTo(candidate.limit()) <= 0;
    }

    private boolean entryWindow(OffsetDateTime time) {
        var start = openingBreakout()
                ? settings.open().plus(StrategyResearchParameters.BAR)
                : settings.entryStart();
        return !time.toLocalTime().isBefore(start)
                && time.toLocalTime().isBefore(settings.entryCutoff());
    }

    private boolean capacity(OffsetDateTime time, boolean reservePending) {
        return positions.size() + (reservePending ? pending.size() : 0)
                        < settings.profile().maxOpenPositions()
                && submissions < settings.profile().maxTradesPerDay()
                && (lastEntry == null
                        || !time.isBefore(
                                lastEntry.plusSeconds(settings.profile().cooldownSeconds())));
    }

    private boolean validSide(Candidate candidate, BigDecimal price) {
        return candidate.side() == OrderSide.BUY
                ? price.compareTo(candidate.stop()) > 0
                : price.compareTo(candidate.stop()) < 0;
    }

    private boolean crossesLimit(Candidate candidate, BigDecimal price) {
        if (baseline() && settings.baselineMarketOrder()) return true;
        return candidate.side() == OrderSide.BUY
                ? price.compareTo(candidate.limit()) <= 0
                : price.compareTo(candidate.limit()) >= 0;
    }

    private boolean stopHit(Position position, BigDecimal price) {
        return position.side() == OrderSide.BUY
                ? price.compareTo(position.stop()) <= 0
                : price.compareTo(position.stop()) >= 0;
    }

    private boolean targetHit(Position position, BigDecimal price) {
        return position.target() != null
                && (position.side() == OrderSide.BUY
                        ? price.compareTo(position.target()) >= 0
                        : price.compareTo(position.target()) <= 0);
    }

    private BigDecimal adverse(BigDecimal price, OrderSide side) {
        BigDecimal cost = settings.friction(price);
        return side == OrderSide.BUY ? price.add(cost) : price.subtract(cost);
    }

    private OrderSide opposite(OrderSide side) {
        return side == OrderSide.BUY ? OrderSide.SELL : OrderSide.BUY;
    }

    private void close(Position position, OffsetDateTime time, BigDecimal exit, String reason) {
        BigDecimal difference =
                position.side() == OrderSide.BUY
                        ? exit.subtract(position.entry())
                        : position.entry().subtract(exit);
        BigDecimal gross = difference.multiply(BigDecimal.valueOf(position.quantity()));
        BigDecimal net =
                gross.subtract(
                        charges(position.entry(), exit, position.side(), position.quantity()));
        netPnl = netPnl.add(net);
        closed.add(
                new Trade(
                        position.symbol(),
                        position.sector(),
                        position.side(),
                        position.enteredAt(),
                        time,
                        position.entry(),
                        exit,
                        position.quantity(),
                        position.risk(),
                        gross,
                        net,
                        reason));
        positions.remove(position.symbol());
    }

    private boolean coversNetRisk(
            Candidate candidate, BigDecimal entry, BigDecimal stop, BigDecimal target, long quantity) {
        BigDecimal shares = BigDecimal.valueOf(quantity);
        BigDecimal netReward = target.subtract(entry).abs().multiply(shares)
                .subtract(charges(entry, target, candidate.side(), quantity));
        BigDecimal netRisk = entry.subtract(stop).abs().multiply(shares)
                .add(charges(entry, stop, candidate.side(), quantity));
        return netReward.compareTo(netRisk) >= 0;
    }

    private BigDecimal charges(BigDecimal entry, BigDecimal exit, OrderSide side, long quantity) {
        BigDecimal buy =
                (side == OrderSide.BUY ? entry : exit).multiply(BigDecimal.valueOf(quantity));
        BigDecimal sell =
                (side == OrderSide.SELL ? entry : exit).multiply(BigDecimal.valueOf(quantity));
        BigDecimal brokerage =
                buy.multiply(BROKERAGE_RATE)
                        .min(BROKERAGE_CAP)
                        .add(sell.multiply(BROKERAGE_RATE).min(BROKERAGE_CAP));
        return buy.add(sell)
                .multiply(EXCHANGE_AND_SEBI_RATE)
                .add(brokerage)
                .multiply(GST_MULTIPLIER)
                .add(buy.multiply(STAMP_RATE))
                .add(sell.multiply(STT_RATE))
                .setScale(2, RoundingMode.UP);
    }

    List<Trade> trades() {
        return List.copyOf(closed);
    }

    int candidates() {
        return candidateCount;
    }

    int openPositions() {
        return positions.size();
    }

    private record QueuedEntry(
            Candidate candidate, OffsetDateTime availableAt, OffsetDateTime expiry) {}

    private record Position(
            String symbol,
            String sector,
            OrderSide side,
            OffsetDateTime enteredAt,
            BigDecimal entry,
            BigDecimal stop,
            BigDecimal target,
            long quantity,
            BigDecimal risk) {}

    record Trade(
            String symbol,
            String sector,
            OrderSide side,
            OffsetDateTime enteredAt,
            OffsetDateTime exitedAt,
            BigDecimal entry,
            BigDecimal exit,
            long quantity,
            BigDecimal risk,
            BigDecimal grossPnl,
            BigDecimal netPnl,
            String reason) {}
}
