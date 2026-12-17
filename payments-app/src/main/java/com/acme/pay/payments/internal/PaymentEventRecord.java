package com.acme.pay.payments.internal;

import com.acme.pay.payments.PaymentCompleted;
import com.acme.pay.payments.PaymentRefunded;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payment_events", schema = "payments")
public class PaymentEventRecord {

    public static final String EVENT_TYPE_PAYMENT_COMPLETED = "PaymentCompleted";
    public static final String EVENT_TYPE_PAYMENT_REFUNDED = "PaymentRefunded";
    public static final int CURRENT_SCHEMA_VERSION = 1;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false, updatable = false)
    private Long id;

    @Column(name = "event_id", nullable = false, updatable = false, unique = true)
    private UUID eventId;

    @Column(name = "event_type", nullable = false, updatable = false, length = 64)
    private String eventType;

    @Column(name = "payment_id", nullable = false, updatable = false)
    private UUID paymentId;

    @Column(name = "merchant_id", nullable = false, updatable = false, length = 64)
    private String merchantId;

    @Column(name = "amount_minor", nullable = false, updatable = false)
    private long amountMinor;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "currency", nullable = false, updatable = false, length = 3, columnDefinition = "CHAR(3)")
    private String currency;

    @Column(name = "occurred_at", nullable = false, updatable = false)
    private Instant occurredAt;

    @Column(name = "schema_version", nullable = false, updatable = false)
    private int schemaVersion;

    protected PaymentEventRecord() {
    }

    private PaymentEventRecord(
            UUID eventId,
            String eventType,
            UUID paymentId,
            String merchantId,
            long amountMinor,
            String currency,
            Instant occurredAt,
            int schemaVersion
    ) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.paymentId = paymentId;
        this.merchantId = merchantId;
        this.amountMinor = amountMinor;
        this.currency = currency;
        this.occurredAt = occurredAt;
        this.schemaVersion = schemaVersion;
    }

    public static PaymentEventRecord completed(PaymentCompleted event) {
        return new PaymentEventRecord(
                UUID.randomUUID(),
                EVENT_TYPE_PAYMENT_COMPLETED,
                event.paymentId().value(),
                event.merchantId().value(),
                event.amount().amountMinor(),
                event.amount().currency(),
                event.completedAt(),
                CURRENT_SCHEMA_VERSION
        );
    }

    public static PaymentEventRecord refunded(PaymentRefunded event) {
        return new PaymentEventRecord(
                UUID.randomUUID(),
                EVENT_TYPE_PAYMENT_REFUNDED,
                event.paymentId().value(),
                event.merchantId().value(),
                event.amount().amountMinor(),
                event.amount().currency(),
                event.refundedAt(),
                CURRENT_SCHEMA_VERSION
        );
    }

    public Long getId() {
        return id;
    }

    public UUID getEventId() {
        return eventId;
    }

    public String getEventType() {
        return eventType;
    }

    public UUID getPaymentId() {
        return paymentId;
    }

    public String getMerchantId() {
        return merchantId;
    }

    public long getAmountMinor() {
        return amountMinor;
    }

    public String getCurrency() {
        return currency;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public int getSchemaVersion() {
        return schemaVersion;
    }
}
