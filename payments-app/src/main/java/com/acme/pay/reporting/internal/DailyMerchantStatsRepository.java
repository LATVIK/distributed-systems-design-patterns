package com.acme.pay.reporting.internal;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

public interface DailyMerchantStatsRepository extends JpaRepository<DailyMerchantStatsEntity, UUID> {

    Optional<DailyMerchantStatsEntity> findByMerchantIdAndDay(String merchantId, LocalDate day);

    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO reporting.daily_merchant_stats (id, merchant_id, day, payments_count, completed_amount_minor, refunded_amount_minor)
            VALUES (:id, :merchantId, :day, 1, :amountMinor, 0)
            ON CONFLICT (merchant_id, day)
            DO UPDATE SET
                payments_count = reporting.daily_merchant_stats.payments_count + 1,
                completed_amount_minor = reporting.daily_merchant_stats.completed_amount_minor + EXCLUDED.completed_amount_minor
            """, nativeQuery = true)
    void upsertCompleted(
            @Param("id") UUID id,
            @Param("merchantId") String merchantId,
            @Param("day") LocalDate day,
            @Param("amountMinor") long amountMinor
    );

    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO reporting.daily_merchant_stats (id, merchant_id, day, payments_count, completed_amount_minor, refunded_amount_minor)
            VALUES (:id, :merchantId, :day, 0, 0, :amountMinor)
            ON CONFLICT (merchant_id, day)
            DO UPDATE SET
                refunded_amount_minor = reporting.daily_merchant_stats.refunded_amount_minor + EXCLUDED.refunded_amount_minor
            """, nativeQuery = true)
    void upsertRefunded(
            @Param("id") UUID id,
            @Param("merchantId") String merchantId,
            @Param("day") LocalDate day,
            @Param("amountMinor") long amountMinor
    );
}
