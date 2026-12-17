package com.acme.ledger;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Validated
@RestController
@RequestMapping("/ledger")
public class LedgerController {

    private final LedgerService ledgerService;

    public LedgerController(LedgerService ledgerService) {
        this.ledgerService = ledgerService;
    }

    @PostMapping("/captures")
    public ResponseEntity<LedgerOperationResponse> recordCapture(@Valid @RequestBody LedgerEntryRequest request) {
        LedgerService.LedgerRecordResult result = ledgerService.recordCapture(request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(result.response());
    }

    @PostMapping("/refunds")
    public ResponseEntity<LedgerOperationResponse> recordRefund(@Valid @RequestBody LedgerEntryRequest request) {
        LedgerService.LedgerRecordResult result = ledgerService.recordRefund(request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(result.response());
    }

    @GetMapping("/merchants/{merchantId}/balance")
    public LedgerBalanceResponse getBalance(
            @PathVariable @NotBlank(message = "merchantId must not be blank") String merchantId,
            @RequestParam(defaultValue = "UAH")
            @Pattern(regexp = "^[A-Z]{3}$", message = "currency must be a 3-letter uppercase ISO code")
            String currency
    ) {
        return ledgerService.balance(merchantId, currency);
    }
}
