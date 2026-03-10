#!/bin/bash

NUM_SERVERS=4
NUM_CLIENTS=1

javac scripts/KeyGeneratorUtil.java
java -cp scripts KeyGeneratorUtil "$NUM_SERVERS"

python3 scripts/generate_resources.py "$NUM_SERVERS"
