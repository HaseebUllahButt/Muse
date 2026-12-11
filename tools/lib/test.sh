#!/usr/bin/env bash
# Laptop tests for the library's pure-Java parts. Usage: tools/lib/test.sh
set -euo pipefail
cd "$(dirname "$0")/../.."
JAR=${ANDROID_HOME:-$HOME/Android/Sdk}/platforms/android-35/android.jar
out=$(mktemp -d)
javac -nowarn -d "$out" src/dev/player/library/MixBuilder.java tools/lib/MixTest.java
java -cp "$out" MixTest
javac -nowarn -cp "$JAR" -d "$out" src/dev/player/library/MusicFolders.java src/dev/player/Prefs.java \
    src/dev/player/library/Library.java src/dev/player/library/*.java tools/lib/FoldersTest.java
java -cp "$out:$JAR" FoldersTest
