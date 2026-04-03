# DepChain Stage 2 — Demo runbook (full network + client)

This guide shows how to run **Stage 2** end-to-end: **HotStuff replicas** + **Besu EVM**, **genesis**, **signed transactions** via `ClientApp`.

**Audience:** evaluators (e.g. course staff) running the project from a clean checkout.

---

## 0) From zero — full clarity checklist

Do these steps **in order** from the machine where you will demo (all paths are relative to the **`DepChain/`** project root).

### 0.1 Required software

| Tool | Notes |
|------|--------|
| **Java 17** | `java -version` |
| **Maven 3.x** | `mvn -version` |
| **Python 3** | `python --version` |
| **`cryptography` (Python)** | Required by the key generator: `pip install cryptography` |

### 0.2 Open the project

```powershell
cd <path-to-extracted-project>/DepChain
```

All commands below assume this folder is the **current working directory**.

### 0.3 Compile

```powershell
mvn compile
```

(Optional package: `mvn -DskipTests package`.)

### 0.4 Generate keys, `cluster-config.json`, and `genesis.json` (recommended)

This step **creates RSA keys** and writes **`config/cluster-config.json`** and **`config/genesis.json`** so that **client account addresses match the generated public keys** (same derivation as the Java node: `hex(SHA-256(DER public key)[12:31])`).  
**Without this alignment, signed transfers are rejected** (`INVALID_SIGNATURE` / unknown sender).

```powershell
python scripts/generate_cluster_config.py -n 4 -c 1 --base-port 9000
```

- **`-n 4`** — four blockchain replicas (matches the four-server demo below).
- **`-c 1`** — one client keypair (`config/keys/clients/client-0/`).
- **`--base-port 9000`** — UDP ports `9000..9003` for servers (default if omitted).

The script prints **client blockchain addresses**; the same values are in `config/genesis.json` under `accounts`, `istCoinBalances`, and `clientAddresses`.

> **Windows PowerShell:** pass arguments as shown. If you use **bash**, you can use the same command without the extra quoting needed elsewhere.

### 0.5 Optional — clean previous on-disk blocks

If you (or a previous run) already created `data/blocks/block-*.json`, delete them **before** a fresh demo so nodes do not **replay** an old chain that does not match the new genesis:

```powershell
Remove-Item -Recurse -Force data\blocks -ErrorAction SilentlyContinue
```

(On Unix: `rm -rf data/blocks`.)

### 0.6 Confirm ports and addresses (read once)

1. Open **`config/cluster-config.json`**: find **`servers[0].port`** (e.g. `9000` for node `0`).
2. **Client UDP port** (where `ClientApp` talks to the node’s `ClientRequestHandler`) is:

   **`clientPort = nodePort + 10000`**

   Example: node `0` on `9000` → client port **`19000`**.
3. Open **`config/genesis.json`**: note the **`accounts[0].address`** (and IST totals if needed). That address is **`client-0`**’s blockchain address after step 0.4.

### 0.7 Start four servers (four terminals)

Keep each process running. From **`DepChain/`**:

| Terminal | Command |
|----------|---------|
| 1 | `mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 0"` |
| 2 | `mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 1"` |
| 3 | `mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 2"` |
| 4 | `mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 3"` |

Expected: nodes load **`config/cluster-config.json`**, initialise **`EvmBlockchainService`** with **`config/genesis.json`** (IST Coin deploy, balances), and listen for consensus + client UDP.

### 0.8 Run client commands (fifth terminal)

Working directory: **`DepChain/`**. Always pass first **`127.0.0.1`**, then **`clientPort`** (§0.6), then a **`command`** keyword and its arguments. Wrap the whole `exec.args=…` string in quotes as in the examples below.

**Shell form (PowerShell):**

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 <clientPort> <command> ..."
```

**`ClientApp` commands** (keyword is case-insensitive; only these five are accepted):

| Command | What it does | Arguments after the keyword | Private key |
|--------|----------------|-----------------------------|-------------|
| **`balance`** | Read-only: **DepCoin** balance + chain tip (`blockHeight`, `blockHash`) for one address. | `<address>` (40 hex chars) | No |
| **`transfer`** | Signed **native DepCoin** transfer (`value` + gas paid in DepCoin). | `<from> <to> <amount> <nonce> <gasPrice> <gasLimit> <privateKeyPath>` | Yes — PEM path must match `from` |
| **`ist-transfer`** | Signed **ERC-20 IST** `transfer(to, amount)` on the IST contract. | `<istCoinAddr> <from> <to> <amount> <nonce> <gasPrice> <gasLimit> <privateKeyPath>` | Yes |
| **`ist-approve`** | Signed **ERC-20 IST** `approve(spender, amount)` (allowance for `transferFrom`). | `<istCoinAddr> <from> <spender> <amount> <nonce> <gasPrice> <gasLimit> <privateKeyPath>` | Yes |
| **`append`** | Stage 1 compatibility: propose an opaque string via consensus (not Stage 2 EVM). | `<value>` (rest of line; can contain spaces if quoted by the shell) | No |

**Notes:**

- **Gas** is always paid from the sender’s **DepCoin** balance (`gasPrice × gasUsed`, capped by `gasLimit`). **IST** amounts in `ist-transfer` / `ist-approve` are **token base units** (see contract / genesis), not gas.
- **`nonce`**: per-account sequence; increment by one for each new transaction from the same `from` address.
- Use addresses and **`istCoinAddress`** from **`config/genesis.json`** after §0.4; see §4 for placeholder examples.

### 0.9 In-process alternative (no multi-terminal network)

To demonstrate **Byzantine client defences** without starting four servers:

```powershell
mvn exec:java "-Dexec.mainClass=depchain.demo.DemoStage2Byzantine" 
```

This runs entirely **in-process** with a temporary block store (see `README.md`).

---

## 1) Prerequisites (reference)

- **Java 17**, **Maven 3.x**, **Python 3** + **`pip install cryptography`**
- After §0.4: **`config/cluster-config.json`**, **`config/genesis.json`**, **`config/keys/**`**
- **`src/main/resources/contracts/ISTCoin.bin`** (bundled; IST Coin deploy at genesis)

---

## 2) Start the blockchain (four servers)

Same as **§0.7**. Working directory must be **`DepChain/`**.

---

## 3) Client command format

```text
<host> <clientPort> <command> [args...]
```

- **`host`:** usually `127.0.0.1`
- **`clientPort`:** `nodePort + 10000` (see **`cluster-config.json`** for each server’s UDP port)
- **`command`:** one of `balance`, `transfer`, `ist-transfer`, `ist-approve`, `append` — see **§0.8** for the full argument list per command.

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=<args...>"
```

---

## 4) Demo commands (after §0.4)

Replace placeholders with values from **your** `genesis.json` and **`cluster-config.json`**:

| Symbol | Meaning |
|--------|--------|
| `<CLIENT0>` | `accounts[0].address` in `genesis.json` (the address for `client-0`) |
| `<PEER>` | Destination `to` address (40-char hex). It need not be in genesis: a transfer creates/credits that account. For a **two-key** demo (balance on both sides with keys under `config/keys/clients/`), run the generator with **`-c 2`** (or more) and use `accounts[1].address` as `<PEER>`. |
| `<IST>` | `istCoinAddress` in `genesis.json` (placeholder contract address in generated genesis) |
| `<PORT>` | `servers[0].port + 10000` (e.g. `19000` for port `9000`) |

With **`-c 1`**, genesis lists **one** funded account (`client-0`). Signed commands must use **`<CLIENT0>`** as `from` and `config/keys/clients/client-0/private.pem`. Use **`-c 2`** if you want **`client-1`** in genesis and `private.pem` for both for richer demos.

### 4.1 Check DepCoin balance

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 <PORT> balance <CLIENT0>"
```

### 4.2 Transfer DepCoin

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 <PORT> transfer <CLIENT0> <PEER> 1000 0 1 21000 config/keys/clients/client-0/private.pem"
```

Parameters: `amount`, `nonce`, `gasPrice`, `gasLimit`, `privateKeyPath`.

### 4.3 Transfer IST Coin (ERC-20)

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 <PORT> ist-transfer <IST> <CLIENT0> <PEER> 500 1 1 200000 config/keys/clients/client-0/private.pem"
```

### 4.4 Approve IST allowance

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 <PORT> ist-approve <IST> <CLIENT0> <PEER> 250 2 1 200000 config/keys/clients/client-0/private.pem"
```

Increment **`nonce`** for each new transaction from the same account.

---

## 5) Suggested demo flow

1. Run §0.4 → §0.5 (optional) → §0.7.
2. **`balance`** for `<CLIENT0>`.
3. **`transfer`** DepCoin `<CLIENT0>` → `<PEER>` (any valid 40-char hex `to`; use a second genesis account if you used **`-c 2`**).
4. **`balance`** again.
5. **`ist-transfer`** / **`ist-approve`** as time allows.

Watch server logs and client output for **`COMMITTED`** / **`REJECTED`**.

---

## 6) Troubleshooting

| Symptom | What to check |
|---------|----------------|
| **Invalid signature / unknown sender** | `from` must equal the address derived from the **`private.pem`** you pass; regenerate with §0.4 or align `genesis.json` manually. |
| **NONCE_MISMATCH** | Use the account’s next nonce after each committed tx. |
| **INSUFFICIENT_BALANCE** | DepCoin must cover `value + gasPrice * gasLimit` (upper bound). |
| **Contract / IST errors** | `ISTCoin.bin` present; `istCoinAddress` in genesis matches deploy in code. |
| **Stale chain** | Delete **`data/blocks/`** and restart all servers after changing genesis. |

---

## 7) Presentation shortcuts

| Goal | Suggestion |
|------|------------|
| **Fastest stable demo** | §0.4 → §0.7, then only **`balance`** queries (read path, no signing). |
| **Full signed path** | Complete §0.4 so **`CLIENT0`** matches **`client-0`** key; then §4.2–4.4. |
| **No multi-terminal** | §0.9 **`DemoStage2Byzantine`**. |

---

## 8) Historical note (legacy placeholder addresses)

Older drafts used fixed demo addresses (`aaaa…`, `bbbb…`) in `genesis.json` **without** matching keys. That breaks **signed** client commands. **§0.4** is the supported fix; the enunciado allows JSON genesis and flexible bootstrap — this runbook chooses **one command** to stay consistent.
