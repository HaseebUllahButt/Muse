#!/usr/bin/env bash
# Laptop tests for the library's pure-Java parts. Usage: tools/lib/test.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
JAR=${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-35/android.jar
out=$(mktemp -d)
trap 'rm -rf "$out"' EXIT
javac -nowarn --release 17 -cp "$JAR" -sourcepath src -d "$out" \
    tools/lib/MixTest.java tools/lib/FoldersTest.java tools/lib/ThumbnailTest.java tools/lib/SharedOrderTest.java
java -cp "$out" MixTest
java -cp "$out:$JAR" FoldersTest
java -cp "$out:$JAR" dev.player.library.ThumbnailTest
java -cp "$out:$JAR" dev.player.library.SharedOrderTest
