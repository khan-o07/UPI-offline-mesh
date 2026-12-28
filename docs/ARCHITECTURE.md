# Architecture and data flow

## System boundary

This repository contains a single Spring Boot application. It simulates the sender and the mesh in the same process; it does not contain a mobile client, Bluetooth implementation, external bank, NPCI integration, or remote bridge service.

```mermaid
flowchart LR
    UI[Dashboard] --> Demo[DemoService]
    Demo --> Crypto[HybridCryptoService]
    Demo --> Mesh[MeshSimulatorService]
    Mesh --> Devices[VirtualDevice instances]
    Devices -->|bridge upload| Ingest[BridgeIngestionService]
    API[REST API] --> Ingest
    Ingest --> Idem[IdempotencyService]
    Ingest --> Crypto
    Ingest --> Settlement[SettlementService]
    Settlement --> DB[(H2 in-memory database)]
```

## Payment path

1. `POST /api/demo/send` calls `DemoService`. The service creates a `PaymentInstruction` with sender, receiver, amount, a random nonce, and the current timestamp.
2. `HybridCryptoService` serializes the instruction, generates a fresh AES-256 key and 12-byte IV, encrypts the instruction using AES-GCM, then wraps the AES key using the server's RSA public key and OAEP padding.
3. The server packages the Base64 ciphertext in a `MeshPacket` and stores it on the selected sender’s phone.
4. `POST /api/mesh/gossip` runs a simplified broadcast across all virtual devices. The simulator carries packet copies and uses packet IDs to avoid storing the same packet twice on a device.
5. `POST /api/mesh/flush` uploads packets held by devices marked as internet-enabled. In the seeded topology, only `phone-bridge` has internet.
6. `BridgeIngestionService` hashes the decoded ciphertext bytes with SHA-256 and tries to atomically claim the hash in an in-memory `ConcurrentHashMap`.
7. If claimed, the service decrypts the packet and checks whether `signedAt` is within the configured freshness window, allowing up to five minutes of clock skew into the future.
8. `SettlementService` locks both accounts in ascending account-name order, checks the sender's balance, changes the two balances, and writes a ledger row in a database transaction. The transaction table has a unique index on the packet hash; account entities use JPA optimistic versioning.

The `nonce` is included in the encrypted instruction but is not independently checked by the ingestion service. The process-local map and database constraint provide duplicate defenses for this demo; they are not a distributed idempotency system.

## Persistence and lifecycle

- H2 is configured as an in-memory database (`jdbc:h2:mem:upimesh`).
- Hibernate creates and drops the schema across application lifecycle.
- Demo accounts are seeded when the database has no accounts.
- Mesh packets, virtual-device state, the RSA key pair, and idempotency claims are held in process memory.
- Restarting the process loses all of the above and creates a new RSA key pair.
- Resetting the mesh clears mesh packets and idempotency claims only. It does not reverse database settlements.

## Main code areas

- `controller/ApiController.java`: JSON endpoints under `/api`.
- `controller/DashboardController.java`: serves the dashboard at `/`.
- `crypto/ServerKeyHolder.java`: generates an ephemeral 2048-bit RSA key pair at startup.
- `crypto/HybridCryptoService.java`: hybrid encryption, decryption, and ciphertext hashing.
- `model/`: account and transaction JPA entities plus packet/instruction records.
- `service/MeshSimulatorService.java`: seeded virtual devices, gossip, and bridge upload simulation.
- `service/BridgeIngestionService.java`: deduplication, decryption, freshness check, and settlement orchestration.
- `service/SettlementService.java`: transactional balance updates and ledger insert.

## Simultaneous deliveries

```mermaid
sequenceDiagram
    participant B as Bridge
    participant I as Ingestion
    participant S as Settlement
    participant D as H2
    B->>I: Upload encrypted packet
    I->>I: Claim hash and validate payload
    I->>S: Submit fresh instruction
    S->>D: Lock accounts in name order
    S->>D: Check packet hash in ledger
    alt Already settled
        S-->>I: Duplicate
    else Insufficient funds or invalid credit
        S-->>I: Roll back
        I->>I: Release this attempt's claim
    else Valid transfer
        S->>D: Commit balances and ledger row
        S-->>I: Transaction ID
    end
    I-->>B: Outcome
```

Each flush snapshots bridge packets and submits them sequentially. Independent HTTP requests can still overlap. Lock ordering serializes competing payments on shared accounts. A failed attempt removes only its own claim token, even when a reset has allowed another request to claim the same hash. Duplicate protection covers identical encrypted packets. Recreating a payment generates new ciphertext and counts as a separate instruction.
