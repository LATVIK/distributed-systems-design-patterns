package com.acme.pay.ledger.internal;

import com.acme.pay.ledger.LedgerApi;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/api/merchants")
public class MerchantController {

    private final LedgerApi ledgerApi;

    public MerchantController(LedgerApi ledgerApi) {
        this.ledgerApi = ledgerApi;
    }

    @GetMapping("/{id}/balance")
    public MerchantBalanceResponse getBalance(
            @PathVariable @NotBlank String id,
            @RequestParam(defaultValue = "UAH")
            @Pattern(regexp = "^[A-Z]{3}$", message = "currency must be a 3-letter uppercase ISO code")
            String currency
    ) {
        Money balance = ledgerApi.balance(MerchantId.of(id), currency);
        return new MerchantBalanceResponse(id, balance.currency(), balance.amountMinor());
    }
}
