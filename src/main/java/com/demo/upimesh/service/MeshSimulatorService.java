package com.demo.upimesh.service;

import com.demo.upimesh.model.MeshPacket;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

@Service
public class MeshSimulatorService {
    private final Map<String, VirtualDevice> devices = new LinkedHashMap<>();
    private final int defaultTtl;
    private final BridgeIngestionService ingestion;

    public MeshSimulatorService(@Value("${demo.packet.ttl:5}") int defaultTtl,
                                BridgeIngestionService ingestion) {
        this.defaultTtl = defaultTtl;
        this.ingestion = ingestion;
        seedDevices();
    }

    private void seedDevices() {
        devices.put("phone-alice", new VirtualDevice("phone-alice", false));
        devices.put("phone-bob", new VirtualDevice("phone-bob", false));
        devices.put("phone-carol", new VirtualDevice("phone-carol", false));
        devices.put("phone-dave", new VirtualDevice("phone-dave", false));
        devices.put("phone-bridge", new VirtualDevice("phone-bridge", true));
    }

    public synchronized void inject(String sender, MeshPacket packet) {
        VirtualDevice origin = devices.get("phone-" + sender);
        if (origin == null || origin.hasInternet()) {
            throw new IllegalArgumentException("Sender has no offline device");
        }
        origin.store(packet);
    }

    public MeshPacket createPacket(String ciphertext) {
        return new MeshPacket(UUID.randomUUID().toString(), defaultTtl, Instant.now(), ciphertext);
    }

    public synchronized int gossipRound() {
        Map<String, MeshPacket> carried = new LinkedHashMap<>();
        for (VirtualDevice device : devices.values()) {
            for (MeshPacket packet : device.packets()) {
                if (packet.ttl() > 0) {
                    carried.merge(packet.packetId(), packet, (a, b) -> a.ttl() >= b.ttl() ? a : b);
                }
            }
        }
        int changed = 0;
        for (MeshPacket packet : carried.values()) {
            MeshPacket copy = new MeshPacket(packet.packetId(), packet.ttl() - 1,
                    packet.createdAt(), packet.ciphertext());
            for (VirtualDevice target : devices.values()) {
                if (target.store(copy)) changed++;
            }
        }
        return changed;
    }

    // Snapshot before database work. A reset does not cancel an upload already in progress.
    private synchronized List<MeshPacket> bridgePackets() {
        return devices.values().stream().filter(VirtualDevice::hasInternet)
                .flatMap(device -> device.packets().stream()).toList();
    }

    public List<BridgeIngestionService.IngestionResult> flushBridges() {
        return bridgePackets().stream().map(ingestion::ingest).toList();
    }

    public synchronized void reset() {
        devices.values().forEach(VirtualDevice::clear);
    }

    public synchronized List<Map<String, Object>> state() {
        List<Map<String, Object>> result = new ArrayList<>();
        for (VirtualDevice device : devices.values()) {
            Map<String, Object> state = new LinkedHashMap<>();
            state.put("id", device.id());
            state.put("hasInternet", device.hasInternet());
            state.put("packetCount", device.packetCount());
            result.add(state);
        }
        return result;
    }

    public synchronized int packetCount() {
        return devices.values().stream().mapToInt(VirtualDevice::packetCount).sum();
    }
}
