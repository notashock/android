#!/usr/bin/env python3
"""Writes assets/dubs.json and desktop/ui/dubs.json: the most popular anime with the languages their main characters have a
voice actor in, for Home's anime rows by language. Hindi, Tamil and Telugu come from indian-dubs.tsv beside it. From AniList (no key) and arm.haglund.dev (IMDb and Kitsu ids).
Run it now and then, before a release: scripts/anime-dubs.py. Takes a few minutes: AniList allows 30 requests a minute."""
import json, pathlib, re, subprocess, time, unicodedata

HOW_MANY = 500
ROOT = pathlib.Path(__file__).resolve().parent.parent
VOICES = "{characters(role:MAIN,perPage:4){edges{voiceActors{languageV2}}}}"


def post(url, body):
    for _ in range(6):
        r = subprocess.run(["curl", "-sS", "-m", "40", "-w", "\n%{http_code}", url, "-H", "Content-Type: application/json", "-d", json.dumps(body)], capture_output=True, text=True)
        text, _, code = r.stdout.rpartition("\n")
        if code == "200":
            return json.loads(text)
        print(url, code, text[:160], "- again in 30 s", flush=True)
        time.sleep(30)
    raise SystemExit(f"{url} does not answer")


def anilist(query):
    time.sleep(2.1)
    return post("https://graphql.anilist.co", {"query": query})["data"]


FIELDS = "id format genres averageScore popularity startDate{year} title{english romaji} coverImage{large}"
plain = lambda s: re.sub(r"[^a-z0-9]+", "", unicodedata.normalize("NFD", s or "").lower())

media = []
for page in range(1, HOW_MANY // 50 + 1):
    media += anilist("{Page(page:%d,perPage:50){media(type:ANIME,sort:POPULARITY_DESC,isAdult:false){%s}}}" % (page, FIELDS))["Page"]["media"]
# The Indian dubs, found by name: the same name, or one that goes on after it ("Konosuba: God's Blessing..."), the most popular one
indian = {}
rows = [l.split("\t") for l in (ROOT / "scripts/indian-dubs.tsv").read_text(encoding="utf-8").splitlines() if l and l[0] != "#"]
for i in range(0, len(rows), 20):
    got = anilist("{%s}" % " ".join(f"a{k}:Page(perPage:6){{media(search:{json.dumps(name)},type:ANIME,isAdult:false){{{FIELDS} synonyms}}}}" for k, (name, _) in enumerate(rows[i:i + 20])))
    for k, (name, langs) in enumerate(rows[i:i + 20]):
        fits = [(0 if plain(name) in names else 1, -m["popularity"], m) for m in got[f"a{k}"]["media"]
                for names in [[plain(x) for x in [*m["title"].values(), *m["synonyms"]]]] if any(n.startswith(plain(name)) for n in names)]
        if not fits:
            print("not found:", name)
            continue
        m = min(fits, key=lambda x: x[:2])[2]
        indian[m["id"]] = langs.split(",")
        if all(x["id"] != m["id"] for x in media):
            media.append(m)
voices = {}   # a list of titles answers without its voice actors: they are asked for title by title, 20 to a request
for i in range(0, len(media), 20):
    got = anilist("{%s}" % " ".join(f"a{m['id']}:Media(id:{m['id']}){VOICES}" for m in media[i:i + 20]))
    for k, v in got.items():
        voices[int(k[1:])] = sorted({x["languageV2"] for e in v["characters"]["edges"] for x in e["voiceActors"] or []} - {"Japanese"} | set(indian.get(int(k[1:]), [])))
ids = []
for i in range(0, len(media), 100):
    ids += post("https://arm.haglund.dev/api/v2/ids", [{"anilist": m["id"]} for m in media[i:i + 100]])

# The seasons of one show share an IMDb id: the most popular one stands for it, with the dubs of all
out, seen = [], {}
for m, x in sorted(zip(media, ids), key=lambda x: -x[0]["popularity"]):
    imdb, kitsu = (x or {}).get("imdb"), (x or {}).get("kitsu")
    dubs = voices.get(m["id"])
    if not imdb or not kitsu or not dubs:
        continue
    if imdb in seen:
        seen[imdb]["dubs"] = sorted({*seen[imdb]["dubs"], *dubs})
        continue
    seen[imdb] = ({"id": imdb, "kitsu": kitsu, "type": "movie" if m["format"] == "MOVIE" else "series", "name": m["title"]["english"] or m["title"]["romaji"],
                "year": str(m["startDate"]["year"] or ""), "rating": f"{(m['averageScore'] or 0) / 10:.1f}", "votes": m["popularity"],
                "poster": m["coverImage"]["large"], "genres": m["genres"], "dubs": dubs})
    out.append(seen[imdb])
text = "[\n" + ",\n".join(json.dumps(t, ensure_ascii=False, separators=(",", ":")) for t in out) + "\n]\n"
for f in ("assets/dubs.json", "desktop/ui/dubs.json"):
    (ROOT / f).write_text(text, encoding="utf-8")
count = {}
for t in out:
    for l in t["dubs"]:
        count[l] = count.get(l, 0) + 1
print(len(out), "anime,", len(text) // 1024, "KB,", dict(sorted(count.items(), key=lambda x: -x[1])))
