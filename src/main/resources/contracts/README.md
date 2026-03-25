# Contract Artifacts

Place the compiled Solidity artifacts here after running the build pipeline.

Expected files (produced by the compilation step — see instructions below):

| File              | Description                                      |
|-------------------|--------------------------------------------------|
| `ISTCoin.bin`     | EVM creation bytecode (hex string, no 0x prefix) |
| `ISTCoin.abi`     | ABI JSON array                                   |

These files are loaded at runtime by `GenesisLoader` to deploy the contract
into the initial EVM world state.

---

## How to compile ISTCoin.sol

### Option A — Remix (browser, easiest)

1. Go to https://remix.ethereum.org
2. Create a new file and paste the contents of `contracts/ISTCoin.sol`.
3. In the **Solidity Compiler** tab:
   - Select compiler version **0.8.20** (or any 0.8.x).
   - Enable **Optimization** (200 runs).
   - Click **Compile ISTCoin.sol**.
4. After compilation, click **ABI** → copy → save as `ISTCoin.abi` here.
5. Click **Bytecode** → copy the `object` field value → save as `ISTCoin.bin` here.
   - The `object` field is the creation bytecode (hex, no 0x prefix).

### Option B — solc (command line)

Requires `solc` installed (https://docs.soliditylang.org/en/latest/installing-solidity.html):

```bash
solc --bin --abi --optimize --optimize-runs 200 \
     -o src/main/resources/contracts/ \
     contracts/ISTCoin.sol
```

This writes `ISTCoin.bin` and `ISTCoin.abi` directly into this folder.

### Option C — Hardhat / Foundry

If you have Node.js available:

```bash
npm install --save-dev hardhat
npx hardhat compile
# artifacts appear in artifacts/contracts/ISTCoin.sol/ISTCoin.json
# extract .bytecode (strip 0x) -> ISTCoin.bin
# extract .abi -> ISTCoin.abi
```

