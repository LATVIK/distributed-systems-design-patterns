package com.acme.ledger;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface LedgerEntryRepository extends JpaRepository<LedgerEntryEntity, UUID> {

    List<LedgerEntryEntity> findByPaymentId(UUID paymentId);

    List<LedgerEntryEntity> findByPaymentIdAndOperation(UUID paymentId, LedgerOperation operation);

    @Query("""
            SELECT COALESCE(SUM(
                CASE WHEN e.direction = com.acme.ledger.LedgerDirection.CREDIT THEN e.amountMinor
                     ELSE -e.amountMinor END
            ), 0)
            FROM LedgerEntryEntity e
            WHERE e.merchantId = :merchantId
              AND e.account = com.acme.ledger.LedgerAccount.MERCHANT
              AND e.currency = :currency
            """)
    long calculateMerchantBalance(@Param("merchantId") String merchantId, @Param("currency") String currency);
}
