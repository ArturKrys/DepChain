# DepChain Stage 2 Demo (Blockchain + Client Commands)

This guide shows how to:

1. Start a Stage 2 DepChain network (with `genesis.json` + EVM).
2. Use the client commands already implemented in `ClientApp`.

---

## 1) Prerequisites

- Java 17
- Maven 3.x
- `config/cluster-config.json` present
- `config/genesis.json` present
- `src/main/resources/contracts/ISTCoin.bin` present

From the project root (`DepChain/`), run:

```powershell
mvn compile
```

If needed, regenerate cluster config and keys (current setup has 4 servers and 1 client):

```powershell
python scripts/generate_cluster_config.py -n 4 -c 1
```

> Important: for signed transactions (`transfer`, `ist-transfer`, `ist-approve`), the `from` address must match the private key used to sign.  
> In your current files, `cluster-config.json` has only `client-0`, while `genesis.json` uses demo addresses (`aaaa...`, `bbbb...`, `cccc...`).  
> If those are not mapped to the real key of `client-0`, signed txs will be rejected by signature validation.

---

## 2) Start the blockchain (4 servers)

Open 4 terminals in `DepChain/` and start one server per terminal:

### Terminal 1

```powershell
mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 0"
```

### Terminal 2

```powershell
mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 1"
```

### Terminal 3

```powershell
mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 2"
```

### Terminal 4

```powershell
mvn exec:java "-Dexec.mainClass=depchain.Main" "-Dexec.args=server 3"
```

You should see logs indicating Stage 2 mode (`EvmBlockchainService`) and node startup.

---

## 3) Client command format

The CLI is:

```text
<host> <clientPort> <command> [args...]
```

- `host`: usually `127.0.0.1`
- `clientPort`: `nodePort + 10000`
  - if node 0 runs on `9000`, client port is `19000`

Run client commands with:

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=<args...>"
```

---

## 4) Demo commands

Examples below are aligned with your current files:

- host: `127.0.0.1`
- target node: node 0 client port `19000`
- configured client key available:
  - `config/keys/clients/client-0/private.pem`
- genesis demo addresses:
  - `A = aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa`
  - `B = bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb`
  - `C = cccccccccccccccccccccccccccccccccccccccc`
- IST contract address in genesis:
  - `1111111111111111111111111111111111111111`

### 4.1 Check DepCoin balance

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 balance aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
```

### 4.2 Transfer DepCoin

Before running this, ensure the `from` address is the one that corresponds to `client-0/private.pem`.  
If your signing key does not map to `A`, replace `A` below with the real address for client-0 and fund it in `genesis.json`.

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 transfer aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb 1000 0 1 21000 config/keys/clients/client-0/private.pem"
```

Parameters:

- `amount=1000`
- `nonce=0` (use next nonce for later txs)
- `gasPrice=1`
- `gasLimit=21000`

### 4.3 Transfer IST Coin (ERC-20 transfer)

Same requirement as above: signer key must match `from`.

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 ist-transfer 1111111111111111111111111111111111111111 aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa cccccccccccccccccccccccccccccccccccccccc 500 1 1 200000 config/keys/clients/client-0/private.pem"
```

### 4.4 Approve IST allowance

Same requirement as above: signer key must match `from`.

```powershell
mvn exec:java "-Dexec.mainClass=depchain.client.ClientApp" "-Dexec.args=127.0.0.1 19000 ist-approve 1111111111111111111111111111111111111111 aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb 250 2 1 200000 config/keys/clients/client-0/private.pem"
```

---

## 5) Suggested demo flow (quick run)

1. Start 4 servers.
2. Run `balance` for account A (`aaaa...`) to verify read path.
3. If signer/address alignment is confirmed, run `transfer` A -> B.
4. Run `balance` for A and B again.
5. Run `ist-transfer` A -> C.
6. Run `ist-approve` A -> B.

Observe receipts (`COMMITTED`/`REJECTED`) and updated balances.

---

## 6) Troubleshooting

- **Rejected: invalid signature / unknown sender**
  - `from` address does not match the private key used for signing.
  - Ensure `genesis.json` addresses and generated key-derived addresses are aligned.
  - In your current setup, this is the most likely issue if signed txs fail.

- **Rejected: NONCE_MISMATCH**
  - Nonce must be the account's next expected nonce.
  - Increment nonce per successful or failed executed tx (gas-charged attempts also move nonce).

- **Rejected: INSUFFICIENT_BALANCE**
  - Sender needs enough DepCoin for `value + gasPrice * gasLimit` (or used gas).

- **Contract not deployed**
  - Check `config/genesis.json` has correct `istCoinAddress`.
  - Confirm `ISTCoin.bin` exists and node started in Stage 2 mode.

---

## 7) Zero-surprise runbook (choose one path)

Use this section to avoid last-minute signature mismatches.

### Option A — Fast / low-risk demo (read-only + server-side flow)

Use when you do not want to change configs now.

What you can reliably demo:

1. Start all 4 servers (Stage 2 mode).
2. Run multiple `balance` queries (`aaaa...`, `bbbb...`, `cccc...`).
3. Show block metadata in replies (`blockHeight`, `blockHash`).
4. (Optional) show logs proving genesis contract deployment and IST distribution.

Pros:

- No config changes.
- Very stable for live presentation.

Cons:

- Does not demonstrate signed tx path (`transfer`, `ist-transfer`, `ist-approve`).

---

### Option B — Full Stage 2 demo (signed tx end-to-end)

Use when you want full command coverage.

Goal: make sure `from` address used in commands is derivable from the private key file used to sign.

Checklist:

1. Keep `cluster-config.json` with client key path (already present: `config/keys/clients/client-0/private.pem`).
2. Derive blockchain address for `client-0/public.pem` using project rule:
   - `hex(SHA-256(pubKeyBytes)[12..31])`
3. Update `config/genesis.json` so at least one funded account equals that derived address:
   - in `accounts`
   - in `istCoinBalances` (if you want IST transfer/approve demo from that account)
   - in `clientAddresses` for id `"0"`
4. Restart nodes after changing genesis/config files.
5. Run commands with:
   - `from = derived client-0 address`
   - `privKeyPath = config/keys/clients/client-0/private.pem`
   - `nonce` increasing per tx.

Pros:

- Full proof of signed transaction path.
- Covers `transfer`, `ist-transfer`, `ist-approve` in one demo.

Cons:

- Requires config alignment before run.

---

### Recommended for presentation day

- If time is short: do **Option A** to guarantee a smooth run.
- If you have 20-30 min prep: do **Option B** and run full Stage 2 flow.
- Best practice: prepare both and keep Option A as fallback.

