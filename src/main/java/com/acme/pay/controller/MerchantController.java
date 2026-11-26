package com.acme.pay.controller;

import com.acme.pay.service.LedgerService;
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

    private final LedgerService ledgerService;

    public MerchantController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @GetMapping("/{id}/balance")
    public MerchantBalanceResponse getBalance(
            @PathVariable @NotBlank String id,
            @RequestParam(defaultValue = "UAH")
            @Pattern(regexp = "^[A-Z]{3}$", message = "currency must be a 3-letter uppercase ISO code")
            String currency
    ) {
        long balanceMinor = ledgerService.getMerchantBalance(id, currency);
        return new MerchantBalanceResponse(id, currency, balanceMinor);
    }
}
