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
    private static final Pattern TXN_REF_PATTERN = Pattern.compile("BSN[0-9A-Z]+");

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

    @Transactional
    public SePayCreateResponse createClubPayment(String participantId) {
        Account account = getCurrentAccount();

        ClubTournamentParticipant clubParticipant = clubParticipantRepo.findByIdWithDetails(participantId)
                .orElseThrow(() -> new InvalidDataException("Khong tim thay dang ky CLB"));

        // Verify caller is owner
        if (!clubParticipant.getClub().getOwner().getId().equals(account.getId())) {
            throw new InvalidDataException("Chi chu CLB moi co the thanh toan");
        }

        // Cho phép thanh toán khi đang chờ (PENDING) hoặc đã tạo giao dịch nhưng chưa xong (PAYMENT_REQUIRED).
        // Trước đây chỉ chấp nhận PENDING → CLB bỏ dở giao dịch bị kẹt tới khi scheduler expire (T1).
        ClubTournamentParticipantStatusEnum st = clubParticipant.getStatus();
        if (st != ClubTournamentParticipantStatusEnum.PENDING
                && st != ClubTournamentParticipantStatusEnum.PAYMENT_REQUIRED) {
            throw new InvalidDataException("Chi co the thanh toan khi dang cho thanh toan");
        }

        Tournament tournament = clubParticipant.getTournament();
        // Phí LUÔN lấy từ cấu hình giải — KHÔNG nhận từ client (chống bypass phí đăng ký).
        // VNĐ không có phần lẻ nên làm tròn về số nguyên để khớp số tiền hiển thị trên QR (T5).
        if (tournament.getClubRegistrationFee() == null
                || tournament.getClubRegistrationFee().signum() <= 0) {
            throw new InvalidDataException("Giai dau chua cau hinh phi dang ky CLB");
        }
        Double paymentAmount = (double) tournament.getClubRegistrationFee()
                .setScale(0, java.math.RoundingMode.HALF_UP).longValueExact();

        // Tái sử dụng giao dịch PENDING còn hạn (idempotent) thay vì tạo trùng.
        TournamentPayment existing = paymentRepo
                .findTopByClubTournamentParticipant_IdOrderByCreatedAtDesc(participantId)
                .orElse(null);
        if (existing != null && existing.getStatus() == PaymentStatusEnum.PENDING) {
            Instant expiry = existing.getCreatedAt().plus(EXPIRY_MINUTES, ChronoUnit.MINUTES);
            if (Instant.now().isBefore(expiry)) {
                // QR cũ còn hiệu lực → trả lại chính nó, đảm bảo participant ở PAYMENT_REQUIRED
                if (st != ClubTournamentParticipantStatusEnum.PAYMENT_REQUIRED) {
                    clubParticipant.setStatus(ClubTournamentParticipantStatusEnum.PAYMENT_REQUIRED);
                    clubParticipantRepo.save(clubParticipant);
                }
                return buildSePayResponse(existing);
            }
            // Hết hạn nhưng scheduler chưa quét → chủ động expire rồi tạo giao dịch mới
            existing.setStatus(PaymentStatusEnum.EXPIRED);
            paymentRepo.save(existing);
        }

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

        // Chỉ chủ thể liên quan mới được xem trạng thái giao dịch
        Account me = getCurrentAccount();
        ClubTournamentParticipant cp = payment.getClubTournamentParticipant();
        if (cp != null && !cp.getClub().getOwner().getId().equals(me.getId())) {
            throw new InvalidDataException("Khong co quyen xem giao dich nay");
        }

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
        // BSN + timestamp + phần base36 ngẫu nhiên → tránh trùng khi tạo cùng millisecond.
        String rand = Long.toString(Math.abs(java.util.UUID.randomUUID().getMostSignificantBits()), 36)
                .toUpperCase();
        return "BSN" + System.currentTimeMillis() + rand;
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
