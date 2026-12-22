package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.config.AutomatedExecutionProperties;
import com.dileephl.marketscanner.model.OrderSide;
import com.dileephl.marketscanner.service.SignalEngine.Candle;
import com.dileephl.marketscanner.service.strategy.StrategySignals.Candidate;
import com.dileephl.marketscanner.util.IntradayTradeEconomics;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class StrategyBook {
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
        if (!variant.openingRangeBreakout() && !entryWindow(availableAt)) return;
        candidateCount++;
        if (!available(candidate.symbol())) return;
        if (baseline()) {
            if (!capacity(availableAt, true)) return;
            lastEntry = availableAt;
            submissions++;
        }
        OffsetDateTime expiry;
        if (variant.openingRangeBreakout() || baseline()) {
            expiry = availableAt.toLocalDate()
                    .atTime(variant.openingRangeBreakout() ? settings.entryCutoff() : settings.cancelPending())
                    .atZone(settings.zone()).toOffsetDateTime();
        } else {
            expiry = availableAt.plus(AutomatedExecutionProperties.ENTRY_LIFETIME);
        }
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
        exitAtOpen(symbol, time, bid, ask);
        enterAtOpen(symbol, time, bid, ask);
    }

    void onShortHorizonOpen(Map<String, Candle> quotes, OffsetDateTime time) {
        quotes.forEach((symbol, minute) -> {
            if (minute.volume() > 0) exitAtOpen(symbol, time, minute.open(), minute.open());
        });
        // Open fills share a timestamp, so resolve limited capacity in signal strength order.
        for (String symbol : List.copyOf(pending.keySet())) {
            Candle minute = quotes.get(symbol);
            if (minute != null && minute.volume() > 0) {
                enterAtOpen(symbol, time, minute.open(), minute.open());
            }
        }
    }

    private void exitAtOpen(String symbol, OffsetDateTime time, BigDecimal bid, BigDecimal ask) {
        var position = positions.get(symbol);
        if (position == null) return;
        BigDecimal exit = position.side() == OrderSide.BUY ? bid : ask;
        if (!time.toLocalTime().isBefore(settings.squareOff())) {
            close(position, time, adverse(exit, opposite(position.side())), "SQUARE_OFF");
        } else if (stopHit(position, exit)) {
            close(position, time, adverse(exit, opposite(position.side())), "STOP");
        } else if (targetHit(position, exit)) {
            close(position, time, position.target(), "TARGET");
        } else if (variant.shortHorizon()
                && !time.isBefore(position.enteredAt().plusMinutes(variant.holdingMinutes()))) {
            close(position, time, adverse(exit, opposite(position.side())), "TIME_EXIT");
        }
    }

    private void enterAtOpen(String symbol, OffsetDateTime time, BigDecimal bid, BigDecimal ask) {
        var entry = pending.get(symbol);
        if (entry == null || !time.isBefore(entry.expiry())) return;
        Candidate candidate = entry.candidate();
        if (variant.openingRangeBreakout() ? time.isBefore(entry.availableAt()) : !time.isAfter(entry.availableAt()))
            return;
        BigDecimal rawPrice = candidate.side() == OrderSide.BUY ? ask : bid;
        BigDecimal marketExit = candidate.side() == OrderSide.BUY ? bid : ask;
        if (!validSide(candidate, marketExit)) {
            pending.remove(symbol);
            return;
        }
        if (variant.openingRangeBreakout() && !breaksOpeningRange(candidate, rawPrice)) return;
        tryFill(candidate, time, rawPrice, ask.subtract(bid));
    }

    void onBreakoutWithinMinute(String symbol, Candle minute) {
        var entry = pending.get(symbol);
        if (entry == null) return;
        Candidate candidate = entry.candidate();
        boolean longSide = candidate.side() == OrderSide.BUY;
        if (breaksOpeningRange(candidate, longSide ? minute.high() : minute.low())) {
            tryFill(candidate, minute.timestamp(), candidate.limit(), BigDecimal.ZERO);
        }
        if (!validSide(candidate, longSide ? minute.low() : minute.high())) {
            pending.remove(symbol);
        }
    }

    /** Fills a working limit order when the minute trades through its price. */
    void onLimitWithinMinute(String symbol, Candle minute) {
        var entry = pending.get(symbol);
        if (entry == null
                || minute.timestamp().isBefore(entry.availableAt())
                || !minute.timestamp().isBefore(entry.expiry())) return;
        Candidate candidate = entry.candidate();
        boolean tradedThrough = candidate.side() == OrderSide.BUY
                ? minute.low().compareTo(candidate.limit()) < 0
                : minute.high().compareTo(candidate.limit()) > 0;
        if (tradedThrough) {
            fill(candidate, minute.timestamp(), candidate.limit(), BigDecimal.ZERO, true);
        }
    }

    private boolean breaksOpeningRange(Candidate candidate, BigDecimal price) {
        return candidate.side() == OrderSide.BUY
                ? price.compareTo(candidate.limit()) > 0
                : price.compareTo(candidate.limit()) < 0;
    }

    private void tryFill(Candidate candidate, OffsetDateTime time, BigDecimal rawPrice, BigDecimal spread) {
        fill(candidate, time, adverse(rawPrice, candidate.side()), spread, false);
    }

    private void fill(Candidate candidate, OffsetDateTime time, BigDecimal entryPrice, BigDecimal spread,
            boolean withinMinute) {
        if (!baseline() && (!entryWindow(time) || !capacity(time, false))) return;
        if (!variant.openingRangeBreakout() && !variant.shortHorizon()
                && !crossesLimit(candidate, entryPrice)) return;
        String symbol = candidate.symbol();
        BigDecimal nominalRisk = entryPrice.subtract(candidate.stop()).abs();
        if (candidate.maxDistance() != null
                && (nominalRisk.compareTo(candidate.maxDistance()) > 0
                        || spread.multiply(BigDecimal.valueOf(4)).compareTo(nominalRisk)
                                > 0)) return;

        BigDecimal expectedStop = adverse(candidate.stop(), opposite(candidate.side()));
        BigDecimal lossPerShare =
                entryPrice
                        .subtract(expectedStop)
                        .abs()
                        .add(IntradayTradeEconomics.estimatedCharges(entryPrice, expectedStop, candidate.side(), 1));
        long quantity = quantity(entryPrice, lossPerShare);
        if (quantity <= 0) return;
        BigDecimal reward = nominalRisk.multiply(settings.targetMultiple());
        BigDecimal target =
                candidate.target() != null
                        ? candidate.target()
                        : candidate.side() == OrderSide.BUY
                                ? entryPrice.add(reward)
                                : entryPrice.subtract(reward);
        if (target.signum() <= 0
                || (candidate.side() == OrderSide.BUY && target.compareTo(entryPrice) <= 0)
                || (candidate.side() == OrderSide.SELL && target.compareTo(entryPrice) >= 0)) {
            pending.remove(symbol);
            return;
        }
        if (variant.shortHorizon()
                && entryPrice.subtract(target).abs().multiply(BigDecimal.valueOf(quantity))
                        .compareTo(IntradayTradeEconomics.estimatedCharges(entryPrice, target, candidate.side(), quantity)) <= 0) {
            pending.remove(symbol);
            return;
        }
        if ((variant == StrategyVariant.CONFIRMED_RETEST
                        || variant == StrategyVariant.RETEST_STRUCTURE_STOP
                        || variant == StrategyVariant.VWAP_PULLBACK)
                && IntradayTradeEconomics.entryBlock(
                        entryPrice, candidate.stop(), target, candidate.side(), quantity).isPresent())
            return;

        positions.put(
                symbol,
                new Position(
                        symbol,
                        candidate.sector(),
                        candidate.side(),
                        time,
                        entryPrice,
                        candidate.stop(),
                        target,
                        quantity,
                        lossPerShare.multiply(BigDecimal.valueOf(quantity)),
                        withinMinute));
        pending.remove(symbol);
        if (!baseline()) {
            lastEntry = time;
            submissions++;
        }
    }

    void onIntraminute(String symbol, Candle minute) {
        Position position = positions.get(symbol);
        if (position == null) return;
        boolean longPosition = position.side() == OrderSide.BUY;
        OffsetDateTime end = minute.timestamp().plusMinutes(1);
        // With unknown intraminute ordering, book the stop first.
        if (stopHit(position, longPosition ? minute.low() : minute.high())) {
            close(position, end, adverse(position.stop(), opposite(position.side())), "STOP");
        } else if (position.filledWithinMinute()
                && minute.timestamp().isEqual(position.enteredAt())) {
            // The favourable extreme may have printed before the limit order filled.
            return;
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
                        .min(capital.divide(price, 0, RoundingMode.DOWN));
        Long cap = settings.maxQuantity();
        if (cap != null) units = units.min(BigDecimal.valueOf(cap));
        return units.longValueExact();
    }

    private boolean baseline() {
        return variant == StrategyVariant.CURRENT_SCANNER;
    }

    private boolean entryWindow(OffsetDateTime time) {
        return !time.toLocalTime().isBefore(settings.entryStart())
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
        return position.side() == OrderSide.BUY
                ? price.compareTo(position.target()) >= 0
                : price.compareTo(position.target()) <= 0;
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
                        IntradayTradeEconomics.estimatedCharges(position.entry(), exit, position.side(), position.quantity()));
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
            BigDecimal risk,
            boolean filledWithinMinute) {}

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
