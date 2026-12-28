package com.demo.upimesh.service;

import com.demo.upimesh.crypto.HybridCryptoService;
import com.demo.upimesh.model.MeshPacket;
import com.demo.upimesh.model.PaymentInstruction;
import com.demo.upimesh.model.Transaction;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;

@Service
public class BridgeIngestionService {
    public enum Outcome { SETTLED, DUPLICATE_DROPPED, INVALID }

    public record IngestionResult(Outcome outcome, String packetHash, String reason, Long transactionId) {}

    private final HybridCryptoService crypto;
    private final IdempotencyService idempotency;
    private final SettlementService settlement;
    private final Duration freshness;

    public BridgeIngestionService(HybridCryptoService crypto,
                                  IdempotencyService idempotency,
                                  SettlementService settlement,
                                  @Value("${demo.packet.freshness-hours:24}") long freshnessHours) {
        this.crypto = crypto;
        this.idempotency = idempotency;
        this.settlement = settlement;
        this.freshness = Duration.ofHours(freshnessHours);
    }

    public IngestionResult ingest(MeshPacket packet) {
        if (packet == null || packet.ciphertext() == null || packet.ciphertext().isBlank()
                || packet.ciphertext().length() > 16_384) {
            return new IngestionResult(Outcome.INVALID, null, "Missing or oversized packet", null);
        }

        String hash;
        try {
            hash = crypto.ciphertextHash(packet.ciphertext());
        } catch (Exception invalid) {
            return new IngestionResult(Outcome.INVALID, null, "Invalid packet", null);
        }

        Object claim = idempotency.claim(hash);
        if (claim == null) return new IngestionResult(Outcome.DUPLICATE_DROPPED, hash, null, null);
        boolean committed = false;
        try {
            PaymentInstruction payment;
            try {
                payment = crypto.decrypt(packet.ciphertext());
            } catch (Exception invalid) {
                return new IngestionResult(Outcome.INVALID, hash, "Invalid packet", null);
            }
            Instant now = Instant.now();
            if (payment == null || payment.signedAt() == null
                    || payment.signedAt().isBefore(now.minus(freshness))
                    || payment.signedAt().isAfter(now.plusSeconds(300))) {
                return new IngestionResult(Outcome.INVALID, hash, "Payment outside freshness window", null);
            }
            Transaction transaction = settlement.settle(
                    payment.sender(), payment.receiver(), payment.amount(), hash);
            committed = true;
            return new IngestionResult(Outcome.SETTLED, hash, null, transaction.getId());
        } catch (SettlementService.DuplicateSettlementException duplicate) {
            committed = true;
            return new IngestionResult(Outcome.DUPLICATE_DROPPED, hash, null, null);
        } catch (IllegalArgumentException rejected) {
            return new IngestionResult(Outcome.INVALID, hash, rejected.getMessage(), null);
        } finally {
            if (!committed) idempotency.release(hash, claim);
        }
    }
}
