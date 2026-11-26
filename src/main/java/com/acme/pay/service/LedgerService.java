package com.acme.pay.service;

import com.acme.pay.entity.LedgerAccount;
import com.acme.pay.entity.LedgerDirection;
import com.acme.pay.entity.LedgerEntryEntity;
import com.acme.pay.entity.PaymentEntity;
import com.acme.pay.repository.LedgerEntryRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class LedgerService {

    private final LedgerEntryRepository ledgerEntryRepository;

    public LedgerService(LedgerEntryRepository ledgerEntryRepository) {
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    public List<LedgerEntryEntity> recordCapture(PaymentEntity payment) {
        Instant now = Instant.now();
        LedgerEntryEntity clearingDebit = new LedgerEntryEntity(
                UUID.randomUUID(),
                payment,
                LedgerAccount.PLATFORM_CLEARING,
                LedgerDirection.DEBIT,
                payment.getAmountMinor(),
                payment.getCurrency(),
                now
        );
        LedgerEntryEntity merchantCredit = new LedgerEntryEntity(
                UUID.randomUUID(),
                payment,
                LedgerAccount.MERCHANT,
                LedgerDirection.CREDIT,
                payment.getAmountMinor(),
                payment.getCurrency(),
                now
        );
        return ledgerEntryRepository.saveAllAndFlush(List.of(clearingDebit, merchantCredit));
    }

    public List<LedgerEntryEntity> recordRefund(PaymentEntity payment) {
        Instant now = Instant.now();
        LedgerEntryEntity merchantDebit = new LedgerEntryEntity(
                UUID.randomUUID(),
                payment,
                LedgerAccount.MERCHANT,
                LedgerDirection.DEBIT,
                payment.getAmountMinor(),
                payment.getCurrency(),
                now
        );
        LedgerEntryEntity clearingCredit = new LedgerEntryEntity(
                UUID.randomUUID(),
                payment,
                LedgerAccount.PLATFORM_CLEARING,
                LedgerDirection.CREDIT,
                payment.getAmountMinor(),
                payment.getCurrency(),
                now
        );
        return ledgerEntryRepository.saveAllAndFlush(List.of(merchantDebit, clearingCredit));
    }

    @Transactional(readOnly = true)
    public long getMerchantBalance(String merchantId, String currency) {
        return ledgerEntryRepository.calculateMerchantBalance(merchantId, currency);
    }
}
