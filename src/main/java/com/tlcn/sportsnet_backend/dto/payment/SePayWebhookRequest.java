package com.tlcn.sportsnet_backend.dto.payment;

import lombok.*;
import lombok.experimental.FieldDefaults;

@Data
@NoArgsConstructor
@AllArgsConstructor
@FieldDefaults(level = AccessLevel.PRIVATE)
public class SePayWebhookRequest {
    Long id;
    String gateway;
    String transactionDate;
    String accountNumber;
    String content;
    String transferType;
    Double transferAmount;
    Double accumulated;
    String referenceCode;
}
