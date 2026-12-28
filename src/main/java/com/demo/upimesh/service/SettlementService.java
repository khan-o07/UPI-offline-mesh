package com.demo.upimesh.service;

import com.demo.upimesh.model.Account;
import com.demo.upimesh.model.AccountRepository;
import com.demo.upimesh.model.Transaction;
import com.demo.upimesh.model.TransactionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

@Service
public class SettlementService {
    private final AccountRepository accounts;
    private final TransactionRepository transactions;

    public SettlementService(AccountRepository accounts, TransactionRepository transactions) {
        this.accounts = accounts;
        this.transactions = transactions;
    }

    private static final BigDecimal MAX_BALANCE = new BigDecimal("99999999999999999.99");

    static void validate(String sender, String receiver, BigDecimal amount) {
        if (sender == null || sender.isBlank() || receiver == null || receiver.isBlank()
                || sender.length() > 255 || receiver.length() > 255 || sender.equals(receiver)) {
            throw new IllegalArgumentException("Choose two distinct accounts");
        }
        if (amount == null || amount.signum() <= 0 || amount.scale() > 2
                || amount.compareTo(MAX_BALANCE) > 0) {
            throw new IllegalArgumentException("Enter a positive amount with at most two decimal places");
        }
    }

    @Transactional
    public Transaction settle(String sender, String receiver, BigDecimal amount, String packetHash) {
        validate(sender, receiver, amount);
        if (packetHash == null || packetHash.isBlank() || packetHash.length() > 64) {
            throw new IllegalArgumentException("Invalid packet identifier");
        }

        // Both directions acquire the same pair of row locks in the same order.
        boolean senderFirst = sender.compareTo(receiver) < 0;
        Account first = lock(senderFirst ? sender : receiver);
        Account second = lock(senderFirst ? receiver : sender);
        Account debit = senderFirst ? first : second;
        Account credit = senderFirst ? second : first;

        // A replay must remain a duplicate even after a full-balance debit or cache reset.
        if (transactions.existsByPacketHash(packetHash)) throw new DuplicateSettlementException();
        if (debit.getBalance().compareTo(amount) < 0) {
            throw new IllegalArgumentException("Insufficient funds");
        }
        BigDecimal nextBalance = credit.getBalance().add(amount);
        if (nextBalance.compareTo(MAX_BALANCE) > 0) {
            throw new IllegalArgumentException("Receiver balance limit exceeded");
        }
        debit.setBalance(debit.getBalance().subtract(amount));
        credit.setBalance(nextBalance);
        return transactions.saveAndFlush(new Transaction(sender, receiver, amount, packetHash));
    }

    private Account lock(String name) {
        return accounts.findLockedByAccountName(name)
                .orElseThrow(() -> new IllegalArgumentException("Unknown account"));
    }

    public static class DuplicateSettlementException extends RuntimeException {}
}
