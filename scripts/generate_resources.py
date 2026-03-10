import json
import sys
import os

# Ensure N is passed as an argument
if len(sys.argv) != 2:
    print("Usage: python generate_resources.py <N>")
    sys.exit(1)

N = int(sys.argv[1])
# Calculate maximum faulty nodes
f = (N - 1) // 3

config = {
    "N": N,
    "f": f,
    "nodes": []
}

# Ensure the keys directory exists
os.makedirs("keys", exist_ok=True)

for i in range(N):
    node = {
        "id": i,
        "host": "127.0.0.1",
        "port": 5000 + i,
        "publicKeyPath": f"keys/server/server_{i}.pub",
        "privateKeyPath": f"keys/server/server_{i}.priv"
    }
    config["nodes"].append(node)

# Write to the resources directory
config_path = "src/main/resources/network.json"
with open(config_path, "w") as outfile:
    json.dump(config, outfile, indent=2)

print(f"Successfully generated {config_path} for N={N}, f={f}")