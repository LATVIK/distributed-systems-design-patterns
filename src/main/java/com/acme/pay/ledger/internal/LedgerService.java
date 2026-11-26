package com.acme.pay.ledger.internal;

import com.acme.pay.ledger.LedgerApi;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class LedgerService implements LedgerApi {

    private final LedgerEntryRepository ledgerEntryRepository;

    public LedgerService(LedgerEntryRepository ledgerEntryRepository) {
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @Override
    @Transactional
    public void recordCapture(PaymentId paymentId, MerchantId merchantId, Money amount) {
        Instant now = Instant.now();
        LedgerEntryEntity clearingDebit = new LedgerEntryEntity(
                UUID.randomUUID(),
                paymentId.value(),
                merchantId.value(),
                LedgerAccount.PLATFORM_CLEARING,
                LedgerDirection.DEBIT,
                amount.amountMinor(),
                amount.currency(),
                now
        );
        LedgerEntryEntity merchantCredit = new LedgerEntryEntity(
                UUID.randomUUID(),
                paymentId.value(),
                merchantId.value(),
                LedgerAccount.MERCHANT,
                LedgerDirection.CREDIT,
                amount.amountMinor(),
                amount.currency(),
                now
        );
        ledgerEntryRepository.saveAllAndFlush(List.of(clearingDebit, merchantCredit));
        verifyDoubleEntryInvariant(paymentId.value());
    }

    @Override
    @Transactional
    public void recordRefund(PaymentId paymentId, MerchantId merchantId, Money amount) {
        Instant now = Instant.now();
        LedgerEntryEntity merchantDebit = new LedgerEntryEntity(
                UUID.randomUUID(),
                paymentId.value(),
                merchantId.value(),
                LedgerAccount.MERCHANT,
                LedgerDirection.DEBIT,
                amount.amountMinor(),
                amount.currency(),
                now
        );
        LedgerEntryEntity clearingCredit = new LedgerEntryEntity(
                UUID.randomUUID(),
                paymentId.value(),
                merchantId.value(),
                LedgerAccount.PLATFORM_CLEARING,
                LedgerDirection.CREDIT,
                amount.amountMinor(),
                amount.currency(),
                now
        );
        ledgerEntryRepository.saveAllAndFlush(List.of(merchantDebit, clearingCredit));
        verifyDoubleEntryInvariant(paymentId.value());
    }

    @Override
    @Transactional(readOnly = true)
    public Money balance(MerchantId merchantId, String currency) {
        long balanceMinor = ledgerEntryRepository.calculateMerchantBalance(merchantId.value(), currency);
        return Money.of(balanceMinor, currency);
    }

    private void verifyDoubleEntryInvariant(UUID paymentId) {
        List<LedgerEntryEntity> entries = ledgerEntryRepository.findByPaymentId(paymentId);
        long debitSum = entries.stream()
                .filter(entry -> entry.getDirection() == LedgerDirection.DEBIT)
                .mapToLong(LedgerEntryEntity::getAmountMinor)
                .sum();
        long creditSum = entries.stream()
                .filter(entry -> entry.getDirection() == LedgerDirection.CREDIT)
                .mapToLong(LedgerEntryEntity::getAmountMinor)
                .sum();
        long distinctCurrencies = entries.stream()
                .map(LedgerEntryEntity::getCurrency)
                .distinct()
                .count();
        if (entries.isEmpty() || distinctCurrencies != 1 || debitSum != creditSum) {
            throw new IllegalStateException(
                    "Ledger double-entry invariant violated for payment " + paymentId
                            + ": debit=" + debitSum + ", credit=" + creditSum
                            + ", distinctCurrencies=" + distinctCurrencies
            );
        }
    }
}
