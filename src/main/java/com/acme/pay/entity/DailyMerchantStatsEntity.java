package com.acme.pay.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(
        name = "daily_merchant_stats",
        uniqueConstraints = @UniqueConstraint(
                name = "uq_daily_merchant_stats_merchant_day",
                columnNames = {"merchant_id", "day"}
        )
)
public class DailyMerchantStatsEntity {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "merchant_id", nullable = false, length = 64)
    private String merchantId;

    @Column(name = "day", nullable = false)
    private LocalDate day;

    @Column(name = "payments_count", nullable = false)
    private long paymentsCount;

    @Column(name = "completed_amount_minor", nullable = false)
    private long completedAmountMinor;

    @Column(name = "refunded_amount_minor", nullable = false)
    private long refundedAmountMinor;

    protected DailyMerchantStatsEntity() {
    }

    public DailyMerchantStatsEntity(
            UUID id,
            String merchantId,
            LocalDate day,
            long paymentsCount,
            long completedAmountMinor,
            long refundedAmountMinor
    ) {
        this.id = id;
        this.merchantId = merchantId;
        this.day = day;
        this.paymentsCount = paymentsCount;
        this.completedAmountMinor = completedAmountMinor;
        this.refundedAmountMinor = refundedAmountMinor;
    }

    @PrePersist
    void onCreate() {
        if (this.id == null) {
            this.id = UUID.randomUUID();
        }
    }

    public UUID getId() {
        return id;
    }

    public void setId(UUID id) {
        this.id = id;
    }

    public String getMerchantId() {
        return merchantId;
    }

    public void setMerchantId(String merchantId) {
        this.merchantId = merchantId;
    }

    public LocalDate getDay() {
        return day;
    }

    public void setDay(LocalDate day) {
        this.day = day;
    }

    public long getPaymentsCount() {
        return paymentsCount;
    }

    public void setPaymentsCount(long paymentsCount) {
        this.paymentsCount = paymentsCount;
    }

    public long getCompletedAmountMinor() {
        return completedAmountMinor;
    }

    public void setCompletedAmountMinor(long completedAmountMinor) {
        this.completedAmountMinor = completedAmountMinor;
    }

    public long getRefundedAmountMinor() {
        return refundedAmountMinor;
    }

    public void setRefundedAmountMinor(long refundedAmountMinor) {
        this.refundedAmountMinor = refundedAmountMinor;
    }
}
