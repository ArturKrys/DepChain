# DepChain – Stage 1 (Dependable Systems)

DepChain project (Stage 1). Java (Maven) implementation with layers: config, network, consensus, failure detection, crypto, blockchain, and client.

---

## Prerequisites

- **Java 17**
- **Maven 3.x**

---

## Structure and features

- **Static membership:** `config` (`SystemConfig`, `NodeInfo`) — addresses and keys known before startup.
- **UDP network:** base communication over UDP (`network/udp`); no TLS. Layered abstractions: Fair Loss → Stubborn → Authenticated Perfect Link (APL).
- **Basic HotStuff consensus:** `consensus/hotstuff` — Init, Propose, Decide (upcall); three phases; quorum 2f+1; leader rotation per view; QC with signatures (Byzantine tolerance).
- **Failure detection:** `FailureDetector` (timeout + heartbeats); when the leader is suspected, the view advances.
- **Blockchain:** `BlockchainService` / `InMemoryBlockchainService` — append-only in memory; upcall on Decide.
- **Client:** `ClientLibrary` with `<append, string>`; `DepChainClientLibrary` (UDP APPEND/DECIDED); `ClientApp` for command line.
- **Tests and demos:** JUnit per layer; network simulator (`NetworkSimulator`) and runnable demos for Byzantine detection and message loss.

---
## Run

```bash
python scripts/generate_cluster_config.py -n 4 -c 1
```

```bash
mvn clean install
```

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
mvn test -Dtest=BasicFairLossLinkTest
mvn test -Dtest=InMemoryBlockchainServiceTest
```

Test classes:

- **`depchain.consensus.HotStuffConsensusTest`** — consensus (4 nodes, one/two decisions); intrusive tests: 1 silent Byzantine node (5 nodes), message loss (drop rate), SILENT leader with view change.
- **`depchain.network.fairloss.BasicFairLossLinkTest`** — Fair Loss Link over UDP.
- **`depchain.blockchain.InMemoryBlockchainServiceTest`** — in-memory blockchain service.

---

## Submission demos

The demos illustrate security and dependability mechanisms. They run **locally** (multiple nodes on the same host, different ports).

**Prerequisite:** `mvn compile` (or `mvn package`).

### Demo 1: One Byzantine node (SILENT)

Consensus with 1 silent node (messages dropped by the simulator) and **failure detector** suspecting that node.

- 5 nodes; node 4 SILENT. Leader (node 0) proposes `"hello"`. All decide; nodes 0–3 come to suspect node 4.

```bash
mvn exec:java "-Dexec.mainClass=depchain.demo.DemoByzantineSilent"
```

With JAR: `java -cp target/depchain-1.0-SNAPSHOT.jar depchain.demo.DemoByzantineSilent`

**Expected result:** All 5 nodes decided `"hello"`; “Failure detector (suspected nodes)” section with node 4 suspected; “Demo finished successfully”.

### Demo 2: Message loss (Stubborn Link)

Consensus with message loss on the network; Stubborn Link (retransmissions) ensures completion.

- 4 nodes; 40% of messages from node 2 to node 0 are dropped. Leader proposes `"demo-value"`. All decide.

```bash
mvn exec:java "-Dexec.mainClass=depchain.demo.DemoMessageLoss"
```

With JAR: `java -cp target/depchain-1.0-SNAPSHOT.jar depchain.demo.DemoMessageLoss`

**Expected result:** All 4 nodes decided `"demo-value"`; “Demo finished successfully”.

### Demo 3: View change (suspected leader)

Shows the **failure detector** and **view change** when the leader of view 0 does not respond (SILENT). Nodes 1–4 advance to view 1 and the new leader (node 1) proposes.

- 5 nodes; node 0 (leader view 0) SILENT. After ~3.5 s (FD timeout), node 1 (leader view 1) proposes `"after-view-change"`. Nodes 1,2,3,4 decide (node 0 may stay in view 0).

```bash
mvn exec:java "-Dexec.mainClass=depchain.demo.DemoViewChange"
```

With JAR: `java -cp target/depchain-1.0-SNAPSHOT.jar depchain.demo.DemoViewChange`

**Expected result:** Messages indicating wait for FD; then “Node 1 proposes”; nodes 1–4 decide; “Current view” section with view ≥ 1 on nodes that advanced; “Demo finished successfully”.

### Demo 4: Client–service flow

Demonstrates the full flow: client sends APPEND, nodes run consensus, client receives DECIDED. The client is implemented in `DepChainClientLibrary` and `ClientRequestHandler` (client port = member port + 10000).

For a demo with real consensus you need **multiple nodes** running (quorum 2f+1). Steps:

1. Start 4 nodes (each with its own config; member ports, e.g. 9000–9003; client ports 19000–19003). This can be done with 4 JVMs running `NodeServer` with suitable configs (the project does not include a multi-process launcher; you can use configs from `SystemConfig.createDemoConfigsWithKeys(4, 9000)` per node).
2. In another process, run the client against one of the nodes, e.g. client port 19000:

```bash
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 hello"
```

The client sends APPEND; the node that receives it proposes via HotStuff; on Decide, the node sends DECIDED to the client. See **Running the client** below for more details.

*(On Windows/PowerShell use quotes: `"-Dexec.mainClass=..."`.)*

---

## Running the client

1. Start one or more nodes (member port + client port = member port + 10000).
2. Client: `host` `clientPort` `value`.

Example (node on 9000 → client port 19000):

```bash
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 hello"
```

Or with JAR: `java -cp target/depchain-1.0-SNAPSHOT.jar depchain.client.ClientApp 127.0.0.1 19000 hello`

---

## Code layout

```
src/main/java/depchain/
  Main                     – entry point
  config/                  – SystemConfig, NodeInfo
  network/
    udp/                   – UdpEndpoint, UdpClient, UdpServer
    fairloss/              – FairLossLink, BasicFairLossLink, SimulatedFairLossLink
    stubborn/              – StubbornLink, BasicStubbornLink
    authenticated/         – AuthenticatedPerfectLink, BasicAuthenticatedPerfectLink
    AplMultiplexer         – 0=consensus, 1=heartbeat; ConsensusNetwork
  failure/                 – FailureDetector, SimpleTimeoutFailureDetector
  consensus/hotstuff/       – HotStuffNode, Block, Vote, QuorumCertificate, LeaderElection, ConsensusWire
  crypto/                  – CryptoProvider, JavaCryptoProvider
  blockchain/              – BlockchainService, InMemoryBlockchainService
  client/                  – ClientLibrary, DepChainClientLibrary, ClientApp
  server/                  – NodeServer, ClientRequestHandler
  simulator/               – NetworkSimulator, ByzantineBehavior
  demo/                    – DemoByzantineSilent, DemoMessageLoss, DemoViewChange
src/test/java/             – tests (HotStuffConsensusTest, BasicFairLossLinkTest, InMemoryBlockchainServiceTest)
```

