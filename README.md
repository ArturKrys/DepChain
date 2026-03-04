DepChain – Stage 1 Skeleton
===========================

This repository contains a **project structure only** for the SEC-2526 DepChain stage 1 assignment, aligned with `project_details.md`.  
All algorithmic and protocol logic (HotStuff, crypto, failure detection, etc.) is intentionally left to be implemented by the project authors.

### Build (Maven)

This project uses **Maven**:

- Compile & run tests: `mvn test`
- Package JAR: `mvn package`
  - The resulting JAR has `depchain.Main` as the `Main-Class` in the manifest.

The standard Maven layout is used (`src/main/java`, `src/test/java`).

### Layout

- `src/main/java/depchain`
  - `Main` – minimal entry point.
  - `config` – static membership and key configuration (`SystemConfig`).
  - `network` – UDP link and `AuthenticatedPerfectLink` abstraction.
  - `consensus/hotstuff` – placeholder `HotStuffNode` with `init`, `propose`, and `onDecide`.
  - `failure` – timeout-based failure detector interface.
  - `crypto` – `CryptoProvider` interface for Java Crypto / threshold signatures.
  - `blockchain` – `BlockchainService` and `InMemoryBlockchainService` (append-only in-memory log).
  - `client` – `ClientLibrary` interface exposing `<append, string>` to applications.
- `src/test/java` – place tests for each layer; example test for `InMemoryBlockchainService`.

### Notes

- Networking must use UDP as required; TLS or secure-channel abstractions are **not** assumed.
- The gap between client `<append, string>` and the BFT interface (`Init`, `Propose`, `Decide`) should be bridged by your own design using the provided structural hooks.
- You should extend this skeleton with your own original implementation to satisfy all assignment requirements.
