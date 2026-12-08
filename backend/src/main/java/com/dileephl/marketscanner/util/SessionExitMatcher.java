package com.dileephl.marketscanner.util;

import com.dileephl.marketscanner.dto.BrokerTrade;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Allocates closing fills oldest-first within one verified broker instrument and product. */
public final class SessionExitMatcher {

    private SessionExitMatcher() {}

    public static List<Match> match(List<BrokerTrade> fills) {
        List<BrokerTrade> ordered =
                fills.stream()
                        .sorted(
                                Comparator.comparing(BrokerTrade::fillTimestamp)
                                        .thenComparingInt(fill -> fill.tradeId().length())
                                        .thenComparing(BrokerTrade::tradeId))
                        .toList();
        var open = new ArrayDeque<Lot>();
        List<Match> matches = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (BrokerTrade fill : ordered) {
            if (!seen.add(fill.tradeId())) continue;
            long remaining = fill.quantity();
            while (remaining > 0
                    && !open.isEmpty()
                    && open.getFirst().fill().side() != fill.side()) {
                Lot entry = open.removeFirst();
                long quantity = Math.min(remaining, entry.quantity());
                matches.add(new Match(entry.fill(), fill, quantity));
                remaining -= quantity;
                if (entry.quantity() > quantity) {
                    open.addFirst(new Lot(entry.fill(), entry.quantity() - quantity));
                }
            }
            if (remaining > 0) open.addLast(new Lot(fill, remaining));
        }
        return matches;
    }

    private record Lot(BrokerTrade fill, long quantity) {}

    public record Match(BrokerTrade entry, BrokerTrade exit, long quantity) {
        public BrokerTrade matchedEntry() {
            return sized(entry, quantity);
        }

        public BrokerTrade matchedExit() {
            return sized(exit, quantity);
        }

        private BrokerTrade sized(BrokerTrade fill, long amount) {
            return new BrokerTrade(
                    fill.tradeId(),
                    fill.orderId(),
                    fill.symbol(),
                    fill.side(),
                    amount,
                    fill.averagePrice(),
                    fill.fillTimestamp());
        }
    }
}
