# DepChain – Stages 1 & 2 (Dependable Systems)

DepChain project (Stages 1 and 2). Java (Maven) implementation with layers: config, network, consensus, failure detection, crypto, blockchain, transaction processing (EVM), and client.

---

## Prerequisites

- **Java 17**
- **Maven 3.x**
- **Python 3** (key/config generation script)

---

## Structure and features

### Stage 1 – BFT Consensus

- **Static membership:** `config` (`SystemConfig`, `NodeInfo`) — addresses and keys known before startup.
- **UDP network:** base communication over UDP (`network/udp`); no TLS. Layered abstractions: Fair Loss → Stubborn → Authenticated Perfect Link (APL).
- **Basic HotStuff consensus:** `consensus/hotstuff` — Init, Propose, Decide (upcall); three phases; quorum 2f+1; leader rotation per view; Quorum Certificates with **threshold signatures** (Ed25519 T-of-N via `com.weavechain:threshold-sig`).
- **Failure detection:** `FailureDetector` (timeout + heartbeats); when the leader is suspected, the view advances.
- **Network fault simulation:** `NetworkController` — configurable per-link drop rates and delays for intrusive tests and demos.
- **Tests and demos:** JUnit per layer; `NetworkController`-based demos for Byzantine detection, message loss, and view change.

### Stage 2 – Transaction Processing & EVM

- **EVM execution:** `WorldStateManager` wrapping Hyperledger Besu (`EVMExecutor.cancun`); DepCoin native balances + Solidity smart contracts.
- **IST Coin:** ERC-20 token (`contracts/ISTCoin.sol`), frontrun-safe `approve`, deployed from genesis.
- **Transaction model:** `Transaction` (from, to, value, input, nonce, gasPrice, gasLimit, signature, txId) + `TransactionReceipt`.
- **Genesis block:** `config/genesis.json` — initial DepCoin balances, IST Coin balances, contract address, client addresses.
- **Byzantine client defences:** `TransactionValidator` — signature, nonce, balance, gas checks before consensus.
- **Mempool & multi-tx blocks:** `Mempool` with fee-priority ordering; blocks carry multiple ordered transactions.
- **Persistence:** `BlockStore` — each decided block serialised (JSON) with world-state snapshot.
- **Client interface:** `SUBMIT_TX`, `QUERY_BALANCE`, `SUBMIT_BLOCK` wire commands; `DepChainClientLibrary` and `ClientApp`.

---

## Run

### 1. Generate keys and cluster config

```bash
python scripts/generate_cluster_config.py -n 4 -c 1
```

### 2. Compile

```bash
mvn clean install
```

### 3. Start a node (Stage 2 with EVM)

```bash
mvn compile exec:java -Dexec.args="server 0 debug"
```

---

## Build (Maven)

- Compile: `mvn compile`
- Package: `mvn package` (JAR in `target/`, Main-Class: `depchain.Main`)

Layout: `src/main/java`, `src/test/java`.

---

## Running tests

All tests (JUnit 5):

```bash
mvn test
```

By class:

```bash
mvn test -Dtest=HotStuffConsensusTest
mvn test -Dtest=FairLossLinkTest
mvn test -Dtest=WorldStateManagerTest
mvn test -Dtest=TransactionCodecTest
mvn test -Dtest=MempoolTest
```

Test classes:

| Class | What it covers |
|---|---|
| `HotStuffConsensusTest` | Consensus (4/5 nodes, 1–2 decisions); intrusive: silent Byzantine node, message loss, view change |
| `FairLossLinkTest` | Fair Loss Link over UDP with `NetworkController` |
| `StubbornLinkTest` | Stubborn Link retransmission |
| `AuthenticatedPerfectLinkTest` | APL authentication and replay prevention |
| `TransactionCodecTest` | Deterministic serialisation, txId, JSON round-trip, wire commands |
| `TransactionValidatorTest` | Structural, signature, nonce, balance validation layers |
| `TransactionValidatorEdgeCaseTest` | Edge cases: invalid address length, missing signature, null txId |
| `WorldStateManagerTest` | DepCoin accounting, EVM contract deploy/call, IST Coin ERC-20 ops |
| `MempoolTest` | Duplicate rejection, gasPrice ordering, nonce-chain adherence, pruneStale |
| `BlockStoreTest` | Persistence round-trip, recovery, malformed file handling |
| `ByzantineIntegrationTest` | Pre-consensus rejection of Byzantine client transactions |
| `EvmBlockchainServiceErrorPathTest` | Duplicate tx, nonce mismatch, non-tx payloads |
| `EvmBlockchainServiceGasFeeTest` | `feePaid` correctness for committed and failed transactions |
| `EvmBlockchainServiceMultiTxBlockTest` | Multi-tx block ordering by gasPrice |
| `GenesisLoaderConformanceTest` | Genesis loading and initial EVM state |
| `BlockchainPersistenceRecoveryTest` | Node recovery from persisted blocks |
| `IstCoinContractSpecTest` | ERC-20 `totalSupply()` and `decimals()` match spec |

---

## Submission demos

The demos illustrate security and dependability mechanisms. They run **locally** (multiple nodes on the same host, different ports).

**Prerequisite:** `mvn compile` (or `mvn package`).

### Demo 1: One Byzantine node (SILENT)

Consensus with 1 silent node and the **failure detector** suspecting it.

- 5 nodes; node 4 SILENT (all its outgoing messages are dropped by `NetworkController`). Node 1 (view-1 leader) proposes `"hello"`. Nodes 0–3 (the 4 correct nodes) decide; node 4 is suspected.

```bash
mvn -Dexec.mainClass=depchain.demo.DemoByzantineSilent exec:java
```

With JAR: `java -cp target/depchain-1.0-SNAPSHOT.jar depchain.demo.DemoByzantineSilent`

**Expected result:** Nodes 0–3 decide `"hello"` (node 4 is SILENT and cannot receive DECIDE via APL); failure detector section shows node 4 suspected; "Demo finished successfully".

### Demo 2: Message loss (Stubborn Link)

Consensus with random message loss on one link (see `NetworkController`); Stubborn Link retransmissions ensure completion.

- 4 nodes; simulated drops from node 2 to node 1 (view-1 leader). All nodes decide `"demo-value"`.

```bash
mvn -Dexec.mainClass=depchain.demo.DemoMessageLoss exec:java
```

With JAR: `java -cp target/depchain-1.0-SNAPSHOT.jar depchain.demo.DemoMessageLoss`

**Expected result:** All 4 nodes decide `"demo-value"`; "Demo finished successfully".

### Demo 3: View change (suspected leader)

Shows the **failure detector** and **view change** when the view-1 leader does not respond.

- 5 nodes; node 1 (view-1 leader) SILENT. After ~6.5 s (FD timeout), node 2 (view-2 leader) proposes `"after-view-change"`. Nodes 0, 2, 3, 4 decide.

```bash
mvn -Dexec.mainClass=depchain.demo.DemoViewChange exec:java
```

With JAR: `java -cp target/depchain-1.0-SNAPSHOT.jar depchain.demo.DemoViewChange`

**Expected result:** Log shows waiting for FD; then node 2 proposes; nodes 0, 2–4 decide; current view ≥ 2 on all non-silent nodes; "Demo finished successfully".

### Demo 4: Byzantine client defences (Stage 2)

Shows the Stage 2 transaction layer's security mechanisms. Runs **in-process** (no real network needed). Demonstrates:

1. Honest DepCoin transfer → committed
2. Honest IST Coin ERC-20 transfer → committed
3. Unknown sender → rejected pre-consensus (`INVALID_SIGNATURE`)
4. Tampered signature → rejected pre-consensus (`INVALID_SIGNATURE`)
5. Replay attack (stale nonce) → rejected pre-consensus (`NONCE_MISMATCH`)
6. Fee exhaustion → rejected pre-consensus (`INSUFFICIENT_BALANCE`)
7. Approval Frontrunning → EVM reverts post-consensus (`EXECUTION_FAILED`)

```bash
mvn -Dexec.mainClass=depchain.demo.DemoStage2Byzantine exec:java
```

With JAR: `java -cp target/depchain-1.0-SNAPSHOT.jar depchain.demo.DemoStage2Byzantine`

**Expected result:** "Results: 7/7 scenarios passed"; "Demo finished successfully".

---

## Running the Stage 2 client

See `DEMO_STAGE2_CLIENT_COMMANDS.md` for a full zero-surprise runbook. Quick reference:

```bash
# Check DepCoin balance
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19001 balance <CLIENT0>"

# Transfer DepCoin
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19001 transfer <CLIENT0> <PEER> 1000 0 1 21000 config/keys/clients/client-0/private.pem"

# Transfer IST Coin
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19001 ist-transfer <IST> <CLIENT0> <PEER> 500 1 1 200000 config/keys/clients/client-0/private.pem"

# Approve IST allowance
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19001 ist-approve <IST> <CLIENT0> <PEER> 250 2 1 200000 config/keys/clients/client-0/private.pem"
```

### Example:

Assuming:
- `CLIENT0 = ab65ee08660fe5b869c44bbaeab3eaa4f3508c96`
- `PEER = 0123456789abcdef0123456789abcdef01234567` (new temporary receiver)
- `IST = 1111111111111111111111111111111111111111`
- node0 client port: `19000` (node0 server port 9000 + 10000)
- private key: `config/keys/clients/client-0/private.pem`

```bash
# Step 1: Generate keys + config + genesis
python scripts/generate_cluster_config.py -n 4 -c 1 --base-port 9000

# Step 2: Compile
mvn clean install

# Step 3: Start 4 servers (each in own terminal)
mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 0"
mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 1"
mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 2"
mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 3"

# Step 4: run client operations
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 balance ab65ee08660fe5b869c44bbaeab3eaa4f3508c96"

mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 transfer ab65ee08660fe5b869c44bbaeab3eaa4f3508c96 0123456789abcdef0123456789abcdef01234567 1000 0 1 21000 config/keys/clients/client-0/private.pem"

mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 balance ab65ee08660fe5b869c44bbaeab3eaa4f3508c96"

mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 ist-transfer 1111111111111111111111111111111111111111 ab65ee08660fe5b869c44bbaeab3eaa4f3508c96 0123456789abcdef0123456789abcdef01234567 500 1 1 200000 config/keys/clients/client-0/private.pem"

mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 ist-approve 1111111111111111111111111111111111111111 ab65ee08660fe5b869c44bbaeab3eaa4f3508c96 0123456789abcdef0123456789abcdef01234567 250 2 1 200000 config/keys/clients/client-0/private.pem"

# Step 5: verify with balance again
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 balance ab65ee08660fe5b869c44bbaeab3eaa4f3508c96"
```

---

## Code layout

```
src/main/java/depchain/
  Main                     – entry point
  config/                  – SystemConfig, NodeInfo
  network/
    udp/                   – UdpEndpoint, UdpClient, UdpServer
    fairloss/              – FairLossLink, FairLossLinkControlled
    stubborn/              – StubbornLink, StubbornLinkControlled
    authenticated/         – AuthenticatedPerfectLink, AuthenticatedPerfectLinkControlled
    NetworkController      – per-link drop/delay simulation (used by FairLossLinkControlled)
    AplMultiplexer         – 0=consensus, 1=heartbeat; ConsensusNetwork
  failure/                 – FailureDetector, SimpleTimeoutFailureDetector
  consensus/hotstuff/      – HotStuffNode, Block, Vote, QuorumCertificate, LeaderElection, ConsensusWire
  crypto/                  – CryptoProvider, JavaCryptoProvider
  blockchain/              – BlockchainService, EvmBlockchainService, WorldStateManager,
                             GenesisLoader, GenesisState, Mempool, BlockStore, BlockRecord,
                             AbiEncoder, InMemoryBlockchainService
  tx/                      – Transaction, TransactionReceipt, TransactionCodec,
                             TransactionValidator, TransactionSigner, AccountStateView, TxErrorCode
  contracts/               – ISTCoin.sol (source), ISTCoin.bin / ISTCoin.abi (compiled)
  client/                  – ClientLibrary, DepChainClientLibrary, ClientApp
  server/                  – NodeServer, ClientRequestHandler
  simulator/               – ByzantineBehavior
  demo/                    – DemoByzantineSilent, DemoMessageLoss, DemoViewChange,
                             DemoStage2Byzantine
config/
  genesis.json             – initial world state (balances, IST Coin address, client addresses)
src/test/java/             – tests (see table above)
doc/
  report-stage2.tex        – Stage 2 report (LaTeX)
```
