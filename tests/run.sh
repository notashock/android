#!/bin/sh
# The search rules, on both apps, against the same cases (needs a JDK and Node; no Android SDK).
set -e
cd "$(dirname "$0")/.."
OUT=$(mktemp -d); trap 'rm -rf "$OUT"' EXIT
javac -encoding UTF-8 -d "$OUT" src/me/champdev/weblock/Find.java tests/me/champdev/weblock/FindTest.java
java -cp "$OUT" me.champdev.weblock.FindTest tests/search-cases.tsv
node tests/find-test.mjs
