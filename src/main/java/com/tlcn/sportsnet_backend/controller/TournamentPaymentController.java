package com.tlcn.sportsnet_backend.controller;

import com.tlcn.sportsnet_backend.config.SePayConfig;
import com.tlcn.sportsnet_backend.dto.payment.SePayWebhookRequest;
import com.tlcn.sportsnet_backend.service.TournamentPaymentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@Slf4j
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/payment")
public class TournamentPaymentController {
    private final TournamentPaymentService paymentService;
    private final SePayConfig sePayConfig;

    @PostMapping("/create")
    public ResponseEntity<?> createPayment(
            @RequestParam String categoryId,
            @RequestParam Double amount
    ) {
        return ResponseEntity.ok(paymentService.createPayment(categoryId, amount));
    }

    // Tạo thanh toán cho Club Tournament
    // Số tiền LUÔN được tính phía server từ phí giải — không nhận từ client (chống bypass phí)
    @PostMapping("/club/create")
    public ResponseEntity<?> createClubPayment(
            @RequestParam String participantId
    ) {
        return ResponseEntity.ok(paymentService.createClubPayment(participantId));
    }

    @GetMapping("/{txnRef}/status")
    public ResponseEntity<?> getStatus(@PathVariable String txnRef) {
        return ResponseEntity.ok(paymentService.getStatus(txnRef));
    }

    // Webhook SePay xác thực bằng header Authorization: Apikey <key>, không dùng JWT
    @PostMapping("/sepay-webhook")
    public ResponseEntity<?> sepayWebhook(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestBody SePayWebhookRequest body
    ) {
        String expected = "Apikey " + sePayConfig.getWebhookKey();
        if (sePayConfig.getWebhookKey() == null || sePayConfig.getWebhookKey().isBlank()
                || !expected.equals(authorization)) {
            return ResponseEntity.status(401).body(Map.of("success", false));
        }
        try {
            paymentService.handleWebhook(body);
        } catch (Exception e) {
            log.error("Error processing SePay webhook: {}", body, e);
            // Trả lỗi để SePay retry — tránh mất giao dịch hợp lệ khi xử lý thất bại (T4)
            return ResponseEntity.status(500).body(Map.of("success", false));
        }
        return ResponseEntity.ok(Map.of("success", true));
    }
}
