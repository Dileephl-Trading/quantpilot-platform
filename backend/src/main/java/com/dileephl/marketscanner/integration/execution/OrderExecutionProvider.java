package com.dileephl.marketscanner.integration.execution;

import com.dileephl.marketscanner.dto.BrokerDayPosition;
import com.dileephl.marketscanner.dto.BrokerOrderRequest;
import com.dileephl.marketscanner.dto.BrokerOrderResponse;
import com.dileephl.marketscanner.dto.BrokerPosition;
import com.dileephl.marketscanner.dto.BrokerTrade;

import java.util.List;

public interface OrderExecutionProvider {

    BrokerOrderResponse place(BrokerOrderRequest request);

    BrokerOrderResponse status(String orderId);

    BrokerOrderResponse cancel(String orderId);

    BrokerOrderResponse modify(String orderId, BrokerOrderRequest request);

    List<BrokerOrderResponse> cancelOpenOrders();

    List<BrokerPosition> positions();

    List<BrokerOrderResponse> squareOffPositions();

    /** Returns broker fills for an order when available. */
    default List<BrokerTrade> trades(String orderId) {
        return List.of();
    }

    /** Returns broker day positions, which may aggregate several orders. */
    default List<BrokerDayPosition> dayPositions() {
        return List.of();
    }
}
