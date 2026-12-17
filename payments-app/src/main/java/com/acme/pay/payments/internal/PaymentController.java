package com.acme.pay.payments.internal;

import com.acme.pay.payments.CreatePaymentCommand;
import com.acme.pay.payments.PaymentApi;
import com.acme.pay.payments.PaymentView;
import com.acme.pay.shared.MerchantId;
import com.acme.pay.shared.Money;
import com.acme.pay.shared.PaymentId;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/payments")
public class PaymentController {

    private final PaymentApi paymentApi;

    public PaymentController(PaymentApi paymentApi) {
        this.paymentApi = paymentApi;
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> createPayment(@Valid @RequestBody CreatePaymentRequest request) {
        PaymentView payment = paymentApi.createPayment(new CreatePaymentCommand(
                request.paymentId(),
                MerchantId.of(request.merchantId()),
                Money.of(request.amountMinor(), request.currency()),
                request.cardToken()
        ));
        return ResponseEntity.status(HttpStatus.CREATED).body(PaymentResponse.from(payment));
    }

    @GetMapping("/{id}")
    public PaymentResponse getPayment(@PathVariable UUID id) {
        return PaymentResponse.from(paymentApi.getPayment(PaymentId.of(id)));
    }

    @PostMapping("/{id}/refund")
    public PaymentResponse refundPayment(@PathVariable UUID id) {
        return PaymentResponse.from(paymentApi.refundPayment(PaymentId.of(id)));
    }
}
