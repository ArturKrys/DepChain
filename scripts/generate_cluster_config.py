#!/usr/bin/env python3

"""
Pre-run helper script to generate static cluster configuration and RSA key pairs.

Usage (from project root):
    python tools/generate_cluster_config.py [-n N] [-c C] [--base-port PORT] [--out-dir PATH]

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
import json
from dataclasses import asdict, dataclass
from pathlib import Path
from typing import List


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


def build_cluster_config(n: int, c: int, base_port: int, out_dir: Path) -> ClusterConfig:
    """Create keys and an in-memory ClusterConfig description."""
    servers: List[NodeConfig] = []
    clients: List[NodeConfig] = []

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
    )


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

    cluster = build_cluster_config(
        n=args.nodes,
        c=args.clients,
        base_port=args.base_port,
        out_dir=out_dir,
    )

    config_file = out_dir / "cluster-config.json"
    write_cluster_config(cluster, config_file)

    print(f"Wrote cluster config to {config_file}")
    print(f"Servers: {cluster.n}, Clients: {cluster.c}")
    print(f"Keys under: {out_dir / 'keys'}")


if __name__ == "__main__":
    main()

