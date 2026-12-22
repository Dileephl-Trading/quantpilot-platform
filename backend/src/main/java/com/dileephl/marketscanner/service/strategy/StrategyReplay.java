package com.dileephl.marketscanner.service.strategy;

import com.dileephl.marketscanner.dto.StrategyResearchView.Comparison;
import com.dileephl.marketscanner.dto.StrategyResearchView.Report;
import com.dileephl.marketscanner.dto.StrategyResearchView.Request;
import com.dileephl.marketscanner.service.SignalEngine.Candle;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;

final class StrategyReplay {
    private final Request request;
    private final StrategyResearchParameters settings;
    private final TimeMatchedVolume volume = new TimeMatchedVolume();
    private final Map<StrategyVariant, StrategyMetrics> development =
            new EnumMap<>(StrategyVariant.class);
    private final Map<StrategyVariant, StrategyMetrics> validation =
            new EnumMap<>(StrategyVariant.class);
    private final Map<StrategyVariant, StrategyMetrics> fullRange =
            new EnumMap<>(StrategyVariant.class);
    private final Set<String> symbolsSeen = new HashSet<>();
    private int missingMinuteBars;

    StrategyReplay(Request request, StrategyResearchParameters settings) {
        this.request = request;
        this.settings = settings;
        for (StrategyVariant variant : StrategyVariant.values()) {
            development.put(variant, new StrategyMetrics());
            validation.put(variant, new StrategyMetrics());
            fullRange.put(variant, new StrategyMetrics());
        }
    }

    void acceptChunk(Map<String, List<Candle>> candles) {
        Map<LocalDate, NavigableMap<OffsetDateTime, Map<String, Candle>>> sessions =
                new TreeMap<>();
        candles.forEach(
                (symbol, history) ->
                        history.forEach(
                                raw -> {
                                    OffsetDateTime time =
                                            raw.timestamp()
                                                    .atZoneSameInstant(settings.zone())
                                                    .toOffsetDateTime();
                                    if (time.toLocalTime().isBefore(settings.open())
                                            || time.toLocalTime().isAfter(settings.squareOff())
                                            || time.toLocalDate().isAfter(request.to())
                                            || time.getSecond() != 0
                                            || time.getNano() != 0) return;
                                    validate(raw);
                                    Candle candle =
                                            new Candle(
                                                    time,
                                                    raw.open(),
                                                    raw.high(),
                                                    raw.low(),
                                                    raw.close(),
                                                    raw.volume());
                                    var bars =
                                            sessions.computeIfAbsent(
                                                            time.toLocalDate(),
                                                            ignored -> new TreeMap<>())
                                                    .computeIfAbsent(
                                                            time, ignored -> new TreeMap<>());
                                    if (bars.putIfAbsent(symbol, candle) != null) {
                                        throw new IllegalStateException(
                                                "Kite returned duplicate minute for "
                                                        + symbol
                                                        + " at "
                                                        + time);
                                    }
                                }));
        sessions.forEach(this::simulate);
    }

    private void simulate(
            LocalDate date, NavigableMap<OffsetDateTime, Map<String, Candle>> minutes) {
        OffsetDateTime start =
                date.atTime(settings.open()).atZone(settings.zone()).toOffsetDateTime();
        OffsetDateTime end =
                date.atTime(settings.squareOff()).atZone(settings.zone()).toOffsetDateTime();
        boolean measured = !date.isBefore(request.from());
        var day = new StrategyDay(settings, volume, true);
        var accumulating = new LinkedHashMap<String, Candle>();
        var counts = new HashMap<String, Integer>();
        Map<String, Candle> last = new HashMap<>();

        for (OffsetDateTime minute = start; !minute.isAfter(end); minute = minute.plusMinutes(1)) {
            var batch = minutes.getOrDefault(minute, Map.of());
            int slot = (int) (Duration.between(start, minute).toMinutes() % 5);
            if (slot == 0 && !accumulating.isEmpty()) {
                accumulating.entrySet().removeIf(entry -> counts.get(entry.getKey()) != 5);
                if (measured) {
                    if (minute.isEqual(start.plus(StrategyResearchParameters.BAR))) {
                        day.queueOpeningBreakouts(accumulating, minute);
                    }
                    day.onCompletedBars(accumulating, minute);
                } else {
                    accumulating.forEach(volume::record);
                }
                accumulating.clear();
                counts.clear();
            }
            if (measured) {
                missingMinuteBars += request.symbols().size() - batch.size();
                symbolsSeen.addAll(batch.keySet());
                day.onMinute(batch, minute);
                batch.forEach(
                        (symbol, candle) -> {
                            if (candle.volume() > 0) last.put(symbol, candle);
                        });
            }
            OffsetDateTime bucket = minute.minusMinutes(slot);
            batch.forEach(
                    (symbol, candle) -> {
                        counts.merge(symbol, 1, Integer::sum);
                        accumulating.compute(
                                symbol, (ignored, previous) -> combine(bucket, previous, candle));
                    });
        }
        if (!measured) return;
        day.finish(last);
        var result = request.validationFrom() == null || date.isBefore(request.validationFrom())
                ? development : validation;
        result.forEach(
                (variant, metrics) -> {
                    var book = day.book(variant);
                    metrics.add(book);
                    fullRange.get(variant).add(book);
                });
    }

    private Candle combine(OffsetDateTime bucket, Candle previous, Candle next) {
        if (previous == null) {
            return new Candle(
                    bucket, next.open(), next.high(), next.low(), next.close(), next.volume());
        }
        return new Candle(
                bucket,
                previous.open(),
                previous.high().max(next.high()),
                previous.low().min(next.low()),
                next.close(),
                previous.volume() + next.volume());
    }

    private void validate(Candle candle) {
        if (candle.low().signum() <= 0
                || candle.low().compareTo(candle.open().min(candle.close())) > 0
                || candle.high().compareTo(candle.open().max(candle.close())) < 0
                || candle.volume() < 0) {
            throw new IllegalStateException("Kite returned invalid values for a minute candle");
        }
    }

    Report report() {
        List<Comparison> comparisons =
                Arrays.stream(StrategyVariant.values())
                        .map(
                                variant ->
                                        new Comparison(
                                                variant,
                                                development.get(variant).view(),
                                                validation.get(variant).view(),
                                                fullRange.get(variant).view()))
                        .toList();
        return new Report(
                request,
                comparisons,
                missingMinuteBars,
                request.symbols().size() - symbolsSeen.size(),
                List.of(
                        "The two first-five-minute breakout variants enter beyond the opening high"
                                + " or low in the direction of that opening bar. Both start with stocks"
                                + " that have 14 previous opening bars. The ranked variant freezes"
                                + " the five highest ratios of current opening volume to its 14-session"
                                + " average, then uses the same entry and exit rules as the unranked"
                                + " variant.",
                        "First-five-minute breakouts use the opposite edge as the stop and the"
                                + " configured target multiple. After entries are allowed by the"
                                + " session settings, the first eligible crossing can fill at the opening"
                                + " level or a worse gap price, plus slippage.",
                        "Relative-Strength Continuation uses three complete five-minute bars and"
                                + " at least five comparable stocks. It requires a 0.50% move, at"
                                + " least 0.30 percentage points beyond the watchlist median and"
                                + " 1.5× same-slot volume versus the last 14 sessions. The stop is"
                                + " the opposite edge of the three-bar range, and the position"
                                + " closes after 30 minutes if still open.",
                        "Price-Shock Reversal requires a 1% move over three complete five-minute"
                                + " bars and a 0.75 percentage point deviation from the median of"
                                + " at least five stocks. The next five-minute close must retrace"
                                + " at least 20% of the shock without touching its midpoint."
                                + " The target is the midpoint,"
                                + " with a stop at the shock or confirmation extreme and a"
                                + " 20-minute hold limit.",
                        "The two short-horizon variants use the first eligible one-minute open"
                                + " after the signal within the existing candidate expiry window,"
                                + " with adverse slippage and estimated charges. Their research"
                                + " rules are adaptations for this watchlist.",
                        "Scanner opening range: "
                                + settings.scanner().getOpeningRangeCandles()
                                + " bars. Warmup: "
                                + settings.scanner().getMinimumCandles()
                                + " bars. Volume threshold: "
                                + settings.scanner().getVolumeMultiplier()
                                + "× the chosen baseline.",
                        "Fresh entries require a strong candle close and a distance within 2×"
                                + " recent true range. Retests have a three-bar window and a 0.2×"
                                + " true-range tolerance. A wick past the cap fixed at the breakout"
                                + " cancels the setup.",
                        "Confirmed retest and VWAP pullback fills need a stop distance and"
                                + " expected net target reward of at least 1 INR per share, with"
                                + " charges no more than 25% of the planned risk.",
                        "Retest with structure stop takes the same setups as Confirmed Retest"
                                + " with the stop beyond the confirmation candle.",
                        "Session t-stat is the mean session result divided by its standard"
                                + " error. With this many strategies, a value near 2 can be chance.",
                        "VWAP pullback looks for a higher low near rising session VWAP. It"
                                + " enters on a close above the pullback high, with the stop below"
                                + " the pullback low and the prior swing high as the target.",
                        "Five-minute decisions use complete groups of minute candles. Limit entries"
                                + " work for two minutes, like live orders. They fill at a better"
                                + " open or when a minute trades through the limit. Same-minute stop"
                                + " and target hits use the stop.",
                        "One-minute open is a market data observation. Spread and slippage are"
                                + " approximated by the selected cost per side.",
                        "Sizes use the current profile's cash, position, daily risk and quantity"
                            + " limits. Broker accepts, rejections and queue priority are outside"
                            + " this simulation.",
                        "Round trips use estimated NSE equity intraday charges at current rates."
                                + " Historical fee changes and broker rounding can differ.",
                        "Sector rank uses returns of other selected stocks in the same sector over"
                                + " the same three-bar window.",
                        "Raw scanner breakout models the indicator signal before the live retest"
                                + " gate. Confirmed retest is the closest replay to live qualification.",
                        "The five-minute research strategies use independent books. Profit and"
                                + " loss sum the net outcomes of winning and losing closed trades.",
                        "Drawdown uses end-of-session equity. Each period counts sessions with"
                                + " data, including sessions with zero trades."));
    }
}
