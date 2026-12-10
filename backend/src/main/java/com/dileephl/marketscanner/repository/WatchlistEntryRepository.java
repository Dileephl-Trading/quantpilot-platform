package com.dileephl.marketscanner.repository;

import com.dileephl.marketscanner.entity.WatchlistEntryEntity;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface WatchlistEntryRepository extends JpaRepository<WatchlistEntryEntity, UUID> {
    @Query(
            value =
                    """
SELECT 1 FROM pg_advisory_xact_lock(hashtext('market_watchlist_entry'), hashtext(:provider))
""",
            nativeQuery = true)
    int lockProvider(@Param("provider") String provider);

    List<WatchlistEntryEntity> findByProviderAndEnabledTrueOrderBySymbolAsc(String provider);

    List<WatchlistEntryEntity> findByProviderAndAutoManagedTrueOrderBySymbolAsc(String provider);

    List<WatchlistEntryEntity> findByProviderAndEnabledTrueAndAutoManagedFalseAndAddedAtBefore(
            String provider, OffsetDateTime cutoff);

    Optional<WatchlistEntryEntity> findByProviderAndInstrumentToken(
            String provider, long instrumentToken);
}
