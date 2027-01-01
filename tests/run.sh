#!/bin/sh
# The search rules and what Home recommends, on both apps, against the same cases (needs a JDK and Node; no Android SDK).
set -e
cd "$(dirname "$0")/.."
OUT=$(mktemp -d); trap 'rm -rf "$OUT"' EXIT
javac -encoding UTF-8 -d "$OUT" src/me/champdev/weblock/Find.java src/me/champdev/weblock/Taste.java tests/me/champdev/weblock/*.java
java -cp "$OUT" me.champdev.weblock.FindTest tests/search-cases.tsv
node tests/find-test.mjs
java -cp "$OUT" me.champdev.weblock.TasteTest tests/taste-cases.tsv
node tests/taste-test.mjs
