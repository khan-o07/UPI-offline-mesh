package com.demo.upimesh.service;

import org.springframework.stereotype.Service;

import java.util.concurrent.ConcurrentHashMap;

@Service
public class IdempotencyService {
    private final ConcurrentHashMap<String, Object> seen = new ConcurrentHashMap<>();

    Object claim(String packetHash) {
        Object token = new Object();
        return seen.putIfAbsent(packetHash, token) == null ? token : null;
    }

    void release(String packetHash, Object token) {
        // Reset may have allowed a new request to claim this hash.
        seen.remove(packetHash, token);
    }

    public void reset() {
        seen.clear();
    }

    public int size() {
        return seen.size();
    }
}
