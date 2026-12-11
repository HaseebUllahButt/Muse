#!/usr/bin/env bash
# Laptop tests for the library's pure-Java parts. Usage: tools/lib/test.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
out=$(mktemp -d)
javac -nowarn -d "$out" src/dev/player/library/MixBuilder.java tools/lib/MixTest.java
java -cp "$out" MixTest
