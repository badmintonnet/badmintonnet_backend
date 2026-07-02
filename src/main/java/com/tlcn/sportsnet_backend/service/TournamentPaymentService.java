package com.tlcn.sportsnet_backend.service;

import com.tlcn.sportsnet_backend.config.SePayConfig;
import com.tlcn.sportsnet_backend.dto.payment.PaymentStatusResponse;
import com.tlcn.sportsnet_backend.dto.payment.SePayCreateResponse;
import com.tlcn.sportsnet_backend.dto.payment.SePayWebhookRequest;
import com.tlcn.sportsnet_backend.entity.*;
import com.tlcn.sportsnet_backend.enums.BadmintonCategoryEnum;
import com.tlcn.sportsnet_backend.enums.ClubTournamentParticipantStatusEnum;
import com.tlcn.sportsnet_backend.enums.PaymentStatusEnum;
import com.tlcn.sportsnet_backend.error.InvalidDataException;
import com.tlcn.sportsnet_backend.repository.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class TournamentPaymentService {

    private static final long EXPIRY_MINUTES = 15;
    private static final Pattern TXN_REF_PATTERN = Pattern.compile("BSN\\d+");

    private final SePayConfig config;
    private final TournamentPaymentRepository paymentRepo;
    private final TournamentParticipantRepository participantRepo;
    private final TournamentTeamRepository teamRepo;
    private final AccountRepository accountRepo;
    private final TournamentCategoryRepository categoryRepo;
    private final ClubTournamentParticipantRepository clubParticipantRepo;

    // ========== INDIVIDUAL TOURNAMENT ==========

    public SePayCreateResponse createPayment(String categoryId, Double amount) {
        Account account = getCurrentAccount();
        TournamentCategory category = categoryRepo.findById(categoryId)
                .orElseThrow(() -> new InvalidDataException("Category not found"));
        boolean isDouble = category.getCategory() != BadmintonCategoryEnum.MEN_SINGLE
                && category.getCategory() != BadmintonCategoryEnum.WOMEN_SINGLE;

        String txnRef = generateTxnRef();

        TournamentPayment payment = TournamentPayment.builder()
                .txnRef(txnRef)
                .amount(amount)
                .status(PaymentStatusEnum.PENDING)
                .build();
        if (isDouble) {
            TournamentTeam tournamentTeam = teamRepo.findByCategoryAndAccount(categoryId, account).orElse(null);
            payment.setTeam(tournamentTeam);
        } else {
            TournamentParticipant participant = participantRepo.findByAccountAndCategory(account, category);
            payment.setParticipant(participant);
        }
        paymentRepo.save(payment);

        return buildSePayResponse(payment);
    }

    // ========== CLUB TOURNAMENT ==========

    public SePayCreateResponse createClubPayment(String participantId, Double amount) {
        Account account = getCurrentAccount();

        ClubTournamentParticipant clubParticipant = clubParticipantRepo.findByIdWithDetails(participantId)
                .orElseThrow(() -> new InvalidDataException("Khong tim thay dang ky CLB"));

        // Verify caller is owner
        if (!clubParticipant.getClub().getOwner().getId().equals(account.getId())) {
            throw new InvalidDataException("Chi chu CLB moi co the thanh toan");
        }

        // Verify status
        if (clubParticipant.getStatus() != ClubTournamentParticipantStatusEnum.PENDING) {
            throw new InvalidDataException("Chi co the thanh toan khi trang thai PENDING");
        }

        Tournament tournament = clubParticipant.getTournament();
        Double paymentAmount = (amount != null) ? amount
                : (tournament.getClubRegistrationFee() != null
                        ? tournament.getClubRegistrationFee().doubleValue()
                        : 0.0);

        String txnRef = generateTxnRef();

        // Update status to PAYMENT_REQUIRED while waiting for the transfer
        clubParticipant.setStatus(ClubTournamentParticipantStatusEnum.PAYMENT_REQUIRED);
        clubParticipantRepo.save(clubParticipant);

        TournamentPayment payment = TournamentPayment.builder()
                .txnRef(txnRef)
                .amount(paymentAmount)
                .status(PaymentStatusEnum.PENDING)
                .clubTournamentParticipant(clubParticipant)
                .build();
        paymentRepo.save(payment);

        return buildSePayResponse(payment);
    }

    // ========== STATUS POLLING ==========

    public PaymentStatusResponse getStatus(String txnRef) {
        TournamentPayment payment = paymentRepo.findByTxnRef(txnRef)
                .orElseThrow(() -> new InvalidDataException("Payment not found"));
        return PaymentStatusResponse.builder()
                .status(payment.getStatus().toString())
                .build();
    }

    // ========== SEPAY WEBHOOK ==========

    @Transactional
    public void handleWebhook(SePayWebhookRequest req) {
        log.info("SePay webhook received: {}", req);

        if (!"in".equals(req.getTransferType())) {
            log.info("Ignoring SePay webhook id={} — transferType={}", req.getId(), req.getTransferType());
            return;
        }
        if (req.getId() != null && paymentRepo.existsBySepayTxId(req.getId())) {
            log.info("Ignoring SePay webhook id={} — already processed", req.getId());
            return;
        }

        String txnRef = extractTxnRef(req.getContent());
        if (txnRef == null) {
            log.warn("SePay webhook id={} — could not extract txnRef from content='{}'", req.getId(), req.getContent());
            return;
        }

        TournamentPayment payment = paymentRepo.findByTxnRef(txnRef).orElse(null);
        if (payment == null) {
            log.warn("SePay webhook id={} — no payment found for txnRef={}", req.getId(), txnRef);
            return;
        }
        if (payment.getStatus() != PaymentStatusEnum.PENDING) {
            log.warn("SePay webhook id={} — payment {} is not PENDING (status={})", req.getId(), txnRef, payment.getStatus());
            return;
        }
        if (req.getTransferAmount() == null || req.getTransferAmount() < payment.getAmount()) {
            log.warn("SePay webhook id={} — insufficient amount for txnRef={}: received={}, expected={}",
                    req.getId(), txnRef, req.getTransferAmount(), payment.getAmount());
            return;
        }

        payment.setStatus(PaymentStatusEnum.SUCCESS);
        payment.setPaidAt(Instant.now());
        payment.setSepayTxId(req.getId());
        payment.setBankCode(req.getGateway());

        if (payment.getClubTournamentParticipant() != null) {
            ClubTournamentParticipant cp = payment.getClubTournamentParticipant();
            cp.setStatus(ClubTournamentParticipantStatusEnum.PAID);
            clubParticipantRepo.save(cp);
        }

        paymentRepo.save(payment);
        log.info("SePay webhook id={} — payment {} marked SUCCESS", req.getId(), txnRef);
    }

    // ========== SCHEDULED EXPIRY ==========

    @Scheduled(fixedRate = 60000)
    @Transactional
    public void expireStalePayments() {
        Instant cutoff = Instant.now().minus(EXPIRY_MINUTES, ChronoUnit.MINUTES);
        List<TournamentPayment> stale = paymentRepo.findByStatusAndCreatedAtBefore(PaymentStatusEnum.PENDING, cutoff);
        for (TournamentPayment payment : stale) {
            payment.setStatus(PaymentStatusEnum.EXPIRED);
            if (payment.getClubTournamentParticipant() != null) {
                ClubTournamentParticipant cp = payment.getClubTournamentParticipant();
                if (cp.getStatus() == ClubTournamentParticipantStatusEnum.PAYMENT_REQUIRED) {
                    cp.setStatus(ClubTournamentParticipantStatusEnum.PENDING);
                    clubParticipantRepo.save(cp);
                }
            }
            paymentRepo.save(payment);
            log.info("Payment {} expired after {} minutes", payment.getTxnRef(), EXPIRY_MINUTES);
        }
    }

    // ========== PRIVATE HELPERS ==========

    private Account getCurrentAccount() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return accountRepo.findByEmail(auth.getName())
                .orElseThrow(() -> new InvalidDataException("Account not found"));
    }

    private String generateTxnRef() {
        return "BSN" + System.currentTimeMillis();
    }

    private String extractTxnRef(String content) {
        if (content == null) return null;
        Matcher matcher = TXN_REF_PATTERN.matcher(content);
        return matcher.find() ? matcher.group() : null;
    }

    private SePayCreateResponse buildSePayResponse(TournamentPayment payment) {
        long amount = Math.round(payment.getAmount());
        String qrUrl = "https://qr.sepay.vn/img"
                + "?acc=" + config.getBankAccount()
                + "&bank=" + config.getBankName()
                + "&amount=" + amount
                + "&des=" + payment.getTxnRef();
        return SePayCreateResponse.builder()
                .txnRef(payment.getTxnRef())
                .amount(payment.getAmount())
                .qrUrl(qrUrl)
                .bankAccount(config.getBankAccount())
                .bankName(config.getBankName())
                .expiresAt(payment.getCreatedAt().plus(EXPIRY_MINUTES, ChronoUnit.MINUTES))
                .build();
    }
}
