#!/bin/sh
# Downloads the ad blocklist the app starts with (it refreshes it itself later). It is not stored in the repository:
#   assets/blocklist.txt   HaGeZi's domain blocklists (https://gitlab.com/hagezi/mirror, GPL-3.0)
# A file that already exists is kept; run with -f to download it again.
# Stops the build when no source has a whole list: an app packed with an empty one blocks nothing on a new install.
set -e
cd "$(dirname "$0")/.."
OUT=assets/blocklist.txt
ENOUGH=50000   # lines; the whole list has about 160,000
enough() { [ -f "$1" ] && [ "$(wc -l < "$1")" -ge $ENOUGH ]; }
[ "$1" != -f ] && enough $OUT && exit 0
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
mkdir -p assets

for from in https://gitlab.com/hagezi/mirror/-/raw/main/dns-blocklists/wildcard https://raw.githubusercontent.com/hagezi/dns-blocklists/main/wildcard; do
  # GitLab answers 429 to busy addresses such as a build server's: --retry waits and asks again
  if curl -fsSL --retry 4 --retry-delay 10 --max-time 60 "$from/pro.mini-onlydomains.txt" -o "$TMP/a" &&
     curl -fsSL --retry 4 --retry-delay 10 --max-time 60 "$from/popupads-onlydomains.txt" -o "$TMP/b"; then
    cat "$TMP/a" "$TMP/b" | grep -v '^#' | grep -v '^$' | sort -u > "$TMP/list" || true
    if enough "$TMP/list"; then mv "$TMP/list" $OUT; echo "fetched $OUT from $from"; exit 0; fi
  fi
done

# Neither has it: the list packed in an earlier release. The app replaces it with a newer one as soon as it can.
OLD=https://github.com/notashock/letsplay/releases/download/v2.32.0/AnantPlay-Android.apk
if curl -fsSL --retry 3 "$OLD" -o "$TMP/old.apk" && unzip -p "$TMP/old.apk" assets/blocklist.txt > "$TMP/list" && enough "$TMP/list"; then
  mv "$TMP/list" $OUT; echo "WARNING: took $OUT from release v2.32.0, the list's own sources did not answer"; exit 0
fi
echo "ERROR: no source has a whole ad blocklist; not building without one" >&2
exit 1
