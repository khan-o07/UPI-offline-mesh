package com.demo.upimesh;

import com.demo.upimesh.crypto.HybridCryptoService;
import com.demo.upimesh.model.*;
import com.demo.upimesh.service.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;

import static com.demo.upimesh.service.BridgeIngestionService.Outcome.*;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class SettlementTest {
    @Autowired AccountRepository accounts;
    @Autowired TransactionRepository ledger;
    @Autowired HybridCryptoService crypto;
    @Autowired BridgeIngestionService bridge;
    @Autowired SettlementService settlement;
    @Autowired IdempotencyService claims;

    private String account(String balance) {
        String name = UUID.randomUUID().toString();
        accounts.save(new Account(name, new BigDecimal(balance)));
        return name;
    }

    private BigDecimal balance(String name) {
        return accounts.findByAccountName(name).orElseThrow().getBalance();
    }

    private MeshPacket packet(String from, String to, String amount, Instant time) throws Exception {
        String id = UUID.randomUUID().toString();
        var payment = new PaymentInstruction(from, to, new BigDecimal(amount), null, id, time);
        return new MeshPacket(id, 5, Instant.now(), crypto.encrypt(payment));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "0.001", "100000000000000000.00"})
    void rejectsInvalidAmountsBeforeChangingMoney(String amount) {
        assertThrows(IllegalArgumentException.class,
                () -> settlement.settle("alice", "bob", new BigDecimal(amount), "invalid"));
        assertFalse(ledger.existsByPacketHash("invalid"));
    }

    @Test
    void rejectsSelfPaymentAndOverflow() {
        String sender = account("1.00");
        String full = account("99999999999999999.99");
        assertThrows(IllegalArgumentException.class, () -> settlement.settle(sender, sender, BigDecimal.ONE, "self"));
        assertThrows(IllegalArgumentException.class, () -> settlement.settle(sender, full, BigDecimal.ONE, "full"));
        assertEquals(new BigDecimal("1.00"), balance(sender));
        assertFalse(ledger.existsByPacketHash("full"));
    }

    @Test
    void refusedPacketCanSettleAfterFundingButNeverTwice() throws Exception {
        String from = account("0.00");
        String to = account("2.00");
        var payment = packet(from, to, "1.00", Instant.now());
        assertEquals(INVALID, bridge.ingest(payment).outcome());
        settlement.settle(to, from, BigDecimal.ONE, UUID.randomUUID().toString());
        var receipt = bridge.ingest(payment);
        assertEquals(SETTLED, receipt.outcome());
        claims.reset();
        var replay = bridge.ingest(payment);
        assertEquals(DUPLICATE_DROPPED, replay.outcome());
        assertEquals(receipt.packetHash(), replay.packetHash());
        assertEquals(new BigDecimal("0.00"), balance(from));
        assertEquals(new BigDecimal("2.00"), balance(to));
    }

    @Test
    void invalidPacketsDoNotConsumeClaims() throws Exception {
        int before = claims.size();
        for (Instant time : new Instant[]{Instant.EPOCH, Instant.now().plusSeconds(600), null}) {
            assertEquals(INVALID, bridge.ingest(packet("alice", "bob", "1", time)).outcome());
        }
        assertEquals(INVALID, bridge.ingest(new MeshPacket("bad", 1, Instant.now(), "%%%")).outcome());
        assertEquals(before, claims.size());
    }

    @Test
    void twoDistinctPacketsCannotSpendTheSameBalance() throws Exception {
        String sender = account("1.00");
        String left = account("0.00");
        String right = account("0.00");
        var a = packet(sender, left, "1.00", Instant.now());
        var b = packet(sender, right, "1.00", Instant.now());
        var start = new CyclicBarrier(2);
        var pool = Executors.newFixedThreadPool(2);
        try {
            var one = pool.submit(() -> { start.await(5, TimeUnit.SECONDS); return bridge.ingest(a); });
            var two = pool.submit(() -> { start.await(5, TimeUnit.SECONDS); return bridge.ingest(b); });
            var first = one.get(10, TimeUnit.SECONDS);
            var second = two.get(10, TimeUnit.SECONDS);
            assertTrue((first.outcome() == SETTLED && second.outcome() == INVALID)
                    || (second.outcome() == SETTLED && first.outcome() == INVALID));
            assertNotEquals(ledger.existsByPacketHash(first.packetHash()), ledger.existsByPacketHash(second.packetHash()));
            assertEquals(new BigDecimal("0.00"), balance(sender));
            assertEquals(new BigDecimal("1.00"), balance(left).add(balance(right)));
        } finally {
            pool.shutdownNow();
        }
    }
}
