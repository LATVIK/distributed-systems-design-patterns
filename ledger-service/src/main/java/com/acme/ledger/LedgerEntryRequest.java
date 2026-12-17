package com.acme.ledger;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record LedgerEntryRequest(
        @NotNull(message = "paymentId must not be null")
        UUID paymentId,

        @NotBlank(message = "merchantId must not be blank")
        @Size(max = 64, message = "merchantId must be at most 64 characters")
        String merchantId,

        @NotNull(message = "amountMinor must not be null")
        @Positive(message = "amountMinor must be greater than zero")
        Long amountMinor,

        @NotBlank(message = "currency must not be blank")
        @Pattern(regexp = "^[A-Z]{3}$", message = "currency must be a 3-letter uppercase ISO code")
        String currency
) {
}
