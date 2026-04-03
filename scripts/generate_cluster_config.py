#!/usr/bin/env python3

"""
Pre-run helper script to generate static cluster configuration and RSA key pairs.

Usage (from project root):
    python scripts/generate_cluster_config.py [-n N] [-c C] [--base-port PORT] [--out-dir PATH]

Defaults:
    N (servers) = 4
    C (clients) = 1
    base port   = 9000

This script produces:
    - config/cluster-config.json
    - config/keys/nodes/node-<id>/{private.pem,public.pem}
    - config/keys/clients/client-<id>/{private.pem,public.pem}

The JSON is intended to be consumed by Java code that constructs
SystemConfig/NodeInfo instances and loads keys from the filesystem.
"""

from __future__ import annotations

import argparse
import hashlib
import json
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import List, Tuple


try:
    from cryptography.hazmat.primitives import serialization
    from cryptography.hazmat.primitives.asymmetric import rsa
    from cryptography.hazmat.backends import default_backend
except ImportError as exc:
    raise SystemExit(
        "The 'cryptography' package is required to run this script.\n"
        "Install it with:\n"
        "    pip install cryptography\n"
    ) from exc


@dataclass
class NodeConfig:
    id: int
    host: str
    port: int
    publicKeyPath: str
    privateKeyPath: str


@dataclass
class ClusterConfig:
    n: int
    c: int
    basePort: int
    servers: List[NodeConfig]
    clients: List[NodeConfig]


def generate_rsa_keypair(key_size: int = 2048) -> rsa.RSAPrivateKey:
    return rsa.generate_private_key(
        public_exponent=65537,
        key_size=key_size,
        backend=default_backend(),
    )


def derive_address(public_key: rsa.RSAPublicKey) -> str:
    """Derive a 40-char hex blockchain address from an RSA public key.

    Algorithm: hex(SHA-256(DER-encoded SubjectPublicKeyInfo bytes)[12:32])
    This is identical to GenesisLoader.deriveAddress() in Java so addresses
    computed here will match those the server derives at runtime.
    """
    pub_bytes = public_key.public_bytes(
        encoding=serialization.Encoding.DER,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )
    digest = hashlib.sha256(pub_bytes).digest()
    return digest[12:32].hex()  # 20 bytes → 40 hex chars


def write_keypair(private_key: rsa.RSAPrivateKey, private_path: Path, public_path: Path) -> None:
    """Write a keypair to PEM files (PKCS#8 private, SubjectPublicKeyInfo public)."""
    private_bytes = private_key.private_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PrivateFormat.PKCS8,
        encryption_algorithm=serialization.NoEncryption(),
    )
    public_bytes = private_key.public_key().public_bytes(
        encoding=serialization.Encoding.PEM,
        format=serialization.PublicFormat.SubjectPublicKeyInfo,
    )

    private_path.parent.mkdir(parents=True, exist_ok=True)
    public_path.parent.mkdir(parents=True, exist_ok=True)

    private_path.write_bytes(private_bytes)
    public_path.write_bytes(public_bytes)


def build_cluster_config(
    n: int, c: int, base_port: int, out_dir: Path
) -> Tuple[ClusterConfig, List[str]]:
    """Create keys and an in-memory ClusterConfig description.

    Returns a tuple of (ClusterConfig, client_addresses) where client_addresses
    is a list of 40-char hex blockchain addresses, one per client, in client-id order.
    """
    servers: List[NodeConfig] = []
    clients: List[NodeConfig] = []
    client_addresses: List[str] = []

    # For now we assume all nodes run on localhost
    host = "127.0.0.1"

    # Server nodes
    for node_id in range(n):
        port = base_port + node_id
        node_dir = out_dir / "keys" / "nodes" / f"node-{node_id}"
        private_path = node_dir / "private.pem"
        public_path = node_dir / "public.pem"

        key = generate_rsa_keypair()
        write_keypair(key, private_path, public_path)

        servers.append(
            NodeConfig(
                id=node_id,
                host=host,
                port=port,
                publicKeyPath=str(public_path.relative_to(out_dir.parent)),
                privateKeyPath=str(private_path.relative_to(out_dir.parent)),
            )
        )

    # Clients
    for client_id in range(c):
        # Clients get ports after servers; this is arbitrary and can be changed later.
        port = base_port + n + client_id
        client_dir = out_dir / "keys" / "clients" / f"client-{client_id}"
        private_path = client_dir / "private.pem"
        public_path = client_dir / "public.pem"

        key = generate_rsa_keypair()
        write_keypair(key, private_path, public_path)

        address = derive_address(key.public_key())
        client_addresses.append(address)

        clients.append(
            NodeConfig(
                id=client_id,
                host=host,
                port=port,
                publicKeyPath=str(public_path.relative_to(out_dir.parent)),
                privateKeyPath=str(private_path.relative_to(out_dir.parent)),
            )
        )

    return ClusterConfig(
        n=n,
        c=c,
        basePort=base_port,
        servers=servers,
        clients=clients,
    ), client_addresses


def write_genesis(
    client_addresses: List[str],
    out_file: Path,
    ist_coin_address: str = "1111111111111111111111111111111111111111",
    dep_coin_per_account: int = 1_000_000,
) -> None:
    """Write config/genesis.json with real addresses derived from client public keys.

    IST Coin total supply in base units = 10_000_000_000 (100M tokens × 100 sub-units).
    The balance is split equally across all clients.
    """
    total_ist = 10_000_000_000
    n_clients = len(client_addresses)
    ist_per_account = total_ist // n_clients if n_clients > 0 else 0

    accounts = [
        {
            "address": addr,
            "depCoinBalance": dep_coin_per_account,
            "label": f"client-{i}",
        }
        for i, addr in enumerate(client_addresses)
    ]
    ist_balances = [
        {"address": addr, "balance": ist_per_account}
        for addr in client_addresses
    ]
    client_map = {str(i): addr for i, addr in enumerate(client_addresses)}

    genesis = {
        "_comment": "DepChain Stage 2 — Genesis Block (block 0). Auto-generated by generate_cluster_config.py.",
        "blockHeight": 0,
        "timestamp": 1700000000000,
        "prevBlockHash": "0000000000000000000000000000000000000000000000000000000000000000",
        "istCoinAddress": ist_coin_address,
        "_comment_addresses": "Addresses are 40-char hex derived from each client's RSA public key: hex(SHA-256(DER)[12:32]).",
        "accounts": accounts,
        "_comment_istCoin": (
            "Initial IST Coin balances (base units: 1 IST = 100 base units, 2 decimals). "
            f"Total must not exceed TOTAL_SUPPLY = {total_ist}."
        ),
        "istCoinBalances": ist_balances,
        "_comment_clientMap": "Maps clientId (from cluster-config.json) to its blockchain address.",
        "clientAddresses": client_map,
    }

    out_file.parent.mkdir(parents=True, exist_ok=True)
    out_file.write_text(json.dumps(genesis, indent=2), encoding="utf-8")


def write_cluster_config(config: ClusterConfig, out_file: Path) -> None:
    """Serialize ClusterConfig to JSON."""
    payload = {
        "n": config.n,
        "c": config.c,
        "basePort": config.basePort,
        "servers": [asdict(s) for s in config.servers],
        "clients": [asdict(c) for c in config.clients],
    }
    out_file.parent.mkdir(parents=True, exist_ok=True)
    out_file.write_text(json.dumps(payload, indent=2), encoding="utf-8")


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(
        description="Generate DepChain cluster configuration and RSA keys."
    )
    parser.add_argument(
        "-n",
        "--nodes",
        type=int,
        default=4,
        help="Number of server nodes (default: 4).",
    )
    parser.add_argument(
        "-c",
        "--clients",
        type=int,
        default=1,
        help="Number of client nodes (default: 1).",
    )
    parser.add_argument(
        "--base-port",
        type=int,
        default=9000,
        help="Base UDP port for servers (default: 9000).",
    )
    parser.add_argument(
        "--out-dir",
        type=Path,
        default=Path("config"),
        help="Base output directory for config and keys (default: ./config).",
    )
    return parser.parse_args()


def main() -> None:
    args = parse_args()
    if args.nodes < 4:
        raise SystemExit("Number of nodes must be greater than 4.")
    if args.clients < 0:
        raise SystemExit("Number of clients cannot be negative.")

    out_dir: Path = args.out_dir.resolve()

    cluster, client_addresses = build_cluster_config(
        n=args.nodes,
        c=args.clients,
        base_port=args.base_port,
        out_dir=out_dir,
    )

    config_file = out_dir / "cluster-config.json"
    write_cluster_config(cluster, config_file)

    genesis_file = out_dir / "genesis.json"
    write_genesis(client_addresses, genesis_file)

    print(f"Wrote cluster config to {config_file}")
    print(f"Wrote genesis block  to {genesis_file}")
    print(f"Servers: {cluster.n}, Clients: {cluster.c}")
    print(f"Keys under: {out_dir / 'keys'}")
    if client_addresses:
        print("Client blockchain addresses:")
        for i, addr in enumerate(client_addresses):
            print(f"  client-{i}: {addr}")


if __name__ == "__main__":
    main()

