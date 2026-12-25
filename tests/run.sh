#!/usr/bin/env bash
# Laptop tests for the plain-Java parsers (tags + LRC). No Android needed.
# SAMPLES=/dir/with/real/files tests/run.sh   (default /tmp/ly/samples; skipped if missing)
set -euo pipefail
cd "$(dirname "$0")/.."
OUT=$(mktemp -d)
javac -nowarn --release 17 -d "$OUT" \
  src/dev/player/huddle/core/*.java tests/dev/player/huddle/ReconnectTest.java \
  src/dev/player/huddle/Net.java tests/dev/player/huddle/NetTest.java \
  tests/dev/player/huddle/core/RouteTest.java \
  tests/dev/player/huddle/core/{TransferHealthTest,ClockHealthTest}.java \
  tests/dev/player/huddle/core/JoinRaceTest.java tests/dev/player/huddle/core/IdleTest.java \
  tests/dev/player/huddle/core/{LogTest,HostTimeTest,MicStartTest}.java \
  tests/dev/player/huddle/core/StreamingTest.java \
  src/dev/player/updates/Release.java tests/dev/player/updates/ReleaseTest.java \
  src/dev/player/tags/{Tags,Bin,Id3,Vorbis,Mp4,Mpeg,Mp3Seek,Riff,TagParser}.java \
  src/dev/player/lyrics/{LyricsDoc,LrcParser,LyricsFile,LyricsCache,LyricsMatch}.java \
  src/dev/player/playback/JumpTime.java tests/dev/player/playback/JumpTimeTest.java \
  src/dev/player/library/SongName.java tests/dev/player/library/SongNameTest.java \
  src/dev/player/library/SharedSender.java tests/dev/player/library/SharedSenderTest.java \
  tests/dev/player/tags/TagParserTest.java tests/dev/player/lyrics/{LrcParserTest,LyricsStorageTest,LyricsMatchTest}.java
java -cp "$OUT" dev.player.huddle.ReconnectTest
java -cp "$OUT" dev.player.huddle.NetTest
java -cp "$OUT" dev.player.huddle.core.RouteTest
java -cp "$OUT" dev.player.huddle.core.TransferHealthTest
java -cp "$OUT" dev.player.huddle.core.ClockHealthTest
java -cp "$OUT" dev.player.huddle.core.JoinRaceTest
java -cp "$OUT" dev.player.huddle.core.IdleTest
java -cp "$OUT" dev.player.huddle.core.LogTest
java -cp "$OUT" dev.player.huddle.core.HostTimeTest
java -cp "$OUT" dev.player.huddle.core.MicStartTest
java -cp "$OUT" dev.player.huddle.core.StreamingTest
java -cp "$OUT" dev.player.updates.ReleaseTest
java -cp "$OUT" dev.player.library.SongNameTest
java -cp "$OUT" dev.player.playback.JumpTimeTest
java -cp "$OUT" dev.player.library.SharedSenderTest
echo "== LrcParserTest"; java -cp "$OUT" dev.player.lyrics.LrcParserTest
java -cp "$OUT" dev.player.lyrics.LyricsStorageTest
java -cp "$OUT" dev.player.lyrics.LyricsMatchTest
echo "== TagParserTest"; java -cp "$OUT" dev.player.tags.TagParserTest
rm -rf "$OUT"
