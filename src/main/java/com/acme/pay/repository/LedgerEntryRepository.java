package com.acme.pay.repository;

import com.acme.pay.entity.LedgerEntryEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntryEntity, UUID> {

    List<LedgerEntryEntity> findByPaymentId(UUID paymentId);

    @Query("""
            SELECT COALESCE(SUM(
                CASE WHEN e.direction = com.acme.pay.entity.LedgerDirection.CREDIT THEN e.amountMinor
                     ELSE -e.amountMinor END
            ), 0)
            FROM LedgerEntryEntity e
            JOIN e.payment p
            WHERE p.merchantId = :merchantId
              AND e.account = com.acme.pay.entity.LedgerAccount.MERCHANT
              AND e.currency = :currency
            """)
    long calculateMerchantBalance(@Param("merchantId") String merchantId, @Param("currency") String currency);
}
