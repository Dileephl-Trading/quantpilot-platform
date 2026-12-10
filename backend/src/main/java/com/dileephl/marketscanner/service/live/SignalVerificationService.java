package com.dileephl.marketscanner.service.live;

import com.dileephl.marketscanner.dto.PagedResponse;
import com.dileephl.marketscanner.dto.SignalVerificationView;
import com.dileephl.marketscanner.entity.SignalVerificationEntity;
import com.dileephl.marketscanner.repository.SignalVerificationRepository;
import com.dileephl.marketscanner.service.SignalEngine;
import com.dileephl.marketscanner.util.TradingHistoryWindow;

import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;

@Service
public class SignalVerificationService {
    private static final int MAX_PAGE_SIZE = 50;
    private final SignalVerificationRepository repository;

    public SignalVerificationService(SignalVerificationRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public void record(
            String provider,
            long instrumentToken,
            String symbol,
            SignalEngine.Candle candle,
            SignalEngine.TradeSignal signal,
            String decision,
            String analysis,
            String orderId) {
        if (signal == null || signal.type() == SignalEngine.SignalType.NO_TRADE) return;
        SignalVerificationEntity entity =
                repository
                        .findByProviderAndInstrumentTokenAndCandleStart(
                                provider, instrumentToken, candle.timestamp())
                        .orElseGet(
                                () ->
                                        new SignalVerificationEntity(
                                                provider,
                                                instrumentToken,
                                                symbol,
                                                candle.timestamp(),
                                                signal.type().name(),
                                                signal.referencePrice(),
                                                signal.vwap(),
                                                signal.invalidationReference(),
                                                signal.openingRangeHigh(),
                                                signal.openingRangeLow(),
                                                signal.averageVolume(),
                                                signal.volumeThreshold(),
                                                analysis));
        entity.update(decision, analysis, orderId);
        repository.save(entity);
    }

    @Transactional(readOnly = true)
    public PagedResponse<SignalVerificationView> page(
            int days, int page, int pageSize, LocalDate date) {
        var window = TradingHistoryWindow.of(date, days);
        return PagedResponse.from(
                repository
                        .findByCandleStartGreaterThanEqualAndCandleStartLessThanOrderByCandleStartDescIdAsc(
                                window.start(),
                                window.end(),
                                PageRequest.of(
                                        Math.max(0, page), Math.clamp(pageSize, 1, MAX_PAGE_SIZE))),
                SignalVerificationEntity::view);
    }
}
