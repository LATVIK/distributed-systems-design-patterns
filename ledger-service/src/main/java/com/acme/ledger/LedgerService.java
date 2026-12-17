package com.acme.ledger;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class LedgerService {

    private final LedgerEntryRepository ledgerEntryRepository;
    private final TransactionTemplate writeTx;
    private final TransactionTemplate readTx;

    public LedgerService(
            LedgerEntryRepository ledgerEntryRepository,
            PlatformTransactionManager transactionManager
    ) {
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.writeTx = new TransactionTemplate(transactionManager);
        this.writeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        this.readTx = new TransactionTemplate(transactionManager);
        this.readTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.readTx.setReadOnly(true);
    }

    public LedgerRecordResult recordCapture(LedgerEntryRequest request) {
        return recordOperation(LedgerOperation.CAPTURE, request);
    }

    public LedgerRecordResult recordRefund(LedgerEntryRequest request) {
        return recordOperation(LedgerOperation.REFUND, request);
    }

    @Transactional(readOnly = true)
    public LedgerBalanceResponse balance(String merchantId, String currency) {
        long amountMinor = ledgerEntryRepository.calculateMerchantBalance(merchantId, currency);
        return new LedgerBalanceResponse(amountMinor, currency);
    }

    private LedgerRecordResult recordOperation(LedgerOperation operation, LedgerEntryRequest request) {
        LedgerRecordResult existing = findExistingOrNull(operation, request);
        if (existing != null) {
            return existing;
        }

        try {
            return writeTx.execute(status -> {
                Instant now = Instant.now();
                List<LedgerEntryEntity> entries = buildEntries(operation, request, now);
                ledgerEntryRepository.saveAllAndFlush(entries);
                verifyDoubleEntryInvariant(request.paymentId(), operation);
                return new LedgerRecordResult(
                        toResponse(operation, request),
                        true
                );
            });
        } catch (DataIntegrityViolationException ex) {
            LedgerRecordResult afterRace = findExistingOrNull(operation, request);
            if (afterRace != null) {
                return afterRace;
            }
            throw ex;
        }
    }

    private LedgerRecordResult findExistingOrNull(LedgerOperation operation, LedgerEntryRequest request) {
        return readTx.execute(status -> {
            List<LedgerEntryEntity> existing = ledgerEntryRepository.findByPaymentIdAndOperation(
                    request.paymentId(),
                    operation
            );
            if (existing.isEmpty()) {
                return null;
            }
            validateReplayMatches(existing, operation, request);
            return new LedgerRecordResult(
                    toResponse(operation, request),
                    false
            );
        });
    }

    private static List<LedgerEntryEntity> buildEntries(
            LedgerOperation operation,
            LedgerEntryRequest request,
            Instant now
    ) {
        LedgerDirection clearingDirection = operation == LedgerOperation.CAPTURE
                ? LedgerDirection.DEBIT
                : LedgerDirection.CREDIT;
        LedgerDirection merchantDirection = operation == LedgerOperation.CAPTURE
                ? LedgerDirection.CREDIT
                : LedgerDirection.DEBIT;

        return List.of(
                new LedgerEntryEntity(
                        UUID.randomUUID(),
                        request.paymentId(),
                        operation,
                        request.merchantId(),
                        LedgerAccount.PLATFORM_CLEARING,
                        clearingDirection,
                        request.amountMinor(),
                        request.currency(),
                        now
                ),
                new LedgerEntryEntity(
                        UUID.randomUUID(),
                        request.paymentId(),
                        operation,
                        request.merchantId(),
                        LedgerAccount.MERCHANT,
                        merchantDirection,
                        request.amountMinor(),
                        request.currency(),
                        now
                )
        );
    }

    private static void validateReplayMatches(
            List<LedgerEntryEntity> existing,
            LedgerOperation operation,
            LedgerEntryRequest request
    ) {
        boolean matches = existing.stream().allMatch(entry ->
                entry.getMerchantId().equals(request.merchantId())
                        && entry.getAmountMinor() == request.amountMinor()
                        && entry.getCurrency().equals(request.currency())
        );
        if (!matches) {
            LedgerEntryEntity sample = existing.getFirst();
            throw new LedgerConflictException(
                    "Idempotency conflict for paymentId=" + request.paymentId()
                            + ", operation=" + operation
                            + ": existing=(" + sample.getMerchantId() + ", "
                            + sample.getAmountMinor() + " " + sample.getCurrency() + ")"
                            + ", requested=(" + request.merchantId() + ", "
                            + request.amountMinor() + " " + request.currency() + ")"
            );
        }
    }

    private void verifyDoubleEntryInvariant(UUID paymentId, LedgerOperation operation) {
        List<LedgerEntryEntity> entries = ledgerEntryRepository.findByPaymentIdAndOperation(paymentId, operation);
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
                            + " (" + operation + "): debit=" + debitSum + ", credit=" + creditSum
                            + ", distinctCurrencies=" + distinctCurrencies
            );
        }
    }

    private static LedgerOperationResponse toResponse(LedgerOperation operation, LedgerEntryRequest request) {
        return new LedgerOperationResponse(
                request.paymentId(),
                request.merchantId(),
                operation.name(),
                request.amountMinor(),
                request.currency(),
                "RECORDED"
        );
    }

    public record LedgerRecordResult(
            LedgerOperationResponse response,
            boolean created
    ) {
    }
}
