package com.demo.upimesh.model;

import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface TransactionRepository extends JpaRepository<Transaction, Long> {
    boolean existsByPacketHash(String packetHash);
    List<Transaction> findTop20ByOrderByIdDesc();
}
