package com.tlcn.sportsnet_backend.dto.payment;

import lombok.*;
import lombok.experimental.FieldDefaults;

import java.time.Instant;

@Builder
@Data
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
public class SePayCreateResponse {
    String txnRef;
    Double amount;
    String qrUrl;
    String bankAccount;
    String bankName;
    Instant expiresAt;
}
