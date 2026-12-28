"""python companion_anchors.py MANIFEST.json ...   (pass both batches together)"""
import json
import sys
from collections import defaultdict
from pathlib import Path

OUTPUT = Path(__file__).resolve().parents[1] / "resources/gates/companion-anchors-v1.tsv"
TILE = "raccoonman/reterraforged/world/worldgen/densityfunction/tile/TileCache"
# Exact counts per declared body, reviewed independently of the build being tested.
# An injector's require/allow can span methods, alternate layouts or exclusive paths.
MULTIPLE = {
    ("TileCache", "computeEntry", "closed"): 2, ("TileCache", "computeEntry", "removeEntry"): 2,
    ("TileCache", "computeEntry", "RETURN"): 3, ("TileCache", "provideIfPresent", "RETURN"): 2,
    ("TileCache", "computeLate", "late"): 3, ("TileCache", "fail", "completeExceptionally"): 2,
    ("TileGenerator", "generateTile", "allOf"): 2, ("CellSampler", "compute", "field"): 2,
    ("CellSampler$CacheChunk", "compute", "field"): 2,
    ("Tile$Chunk", "getCell", "15"): 2, ("Tile$Chunk", "sample", "15"): 2,
}


def selected(host):
    layouts = host.get("rtfAlternatives", [])
    if not layouts:
        return host["hooks"]
    phased, = (entry for entry in layouts if entry["layout"] == "phased")
    return [h for h in host["hooks"] if h["branch"] not in phased["replaces"]] + phased["hooks"]


def sites(hook):
    owner, method, desc = hook["class"], hook["method"], hook["desc"]
    at = hook.get("injector", {}).get("selector", {}).get("at", [])
    if isinstance(at, dict):
        at = [at]
    for a in hook.get("anchors", []):
        op = a["type"]
        target, name, sig = a.get("owner", ""), a.get("name", ""), a.get("desc", "")
        if op == "NEW":
            target, name, sig = target or sig, "", ""
        ref = f"L{target};{name}{sig}"
        ordinal = next((p["ordinal"] for p in at if "ordinal" in p and
                        p["value"] == op and p.get("target", ref) == ref), -1)
        yield owner, method, desc, op, target, name, sig, a.get("ordinal", ordinal)
    for point in at:
        if point["value"] in ("HEAD", "RETURN"):
            yield owner, method, desc, point["value"], "", "", "", point.get("ordinal", -1)
    # Preserve the paths into the hooked body as well as the instructions inside it.
    if owner == TILE and method == "computeEntry" and hook["branch"] == "phased-tile-notify":
        for entry in ("queue", "queueAtChunk"):
            yield TILE, entry, "(II)V", "INVOKE", TILE, "queue", "(IIJ)V", -1
        yield TILE, "queue", "(IIJ)V", "INVOKE", TILE, method, desc, -1


rows = defaultdict(set)
sources = set()
for file in sys.argv[1:]:
    data = json.loads(Path(file).read_text(encoding="utf-8-sig"))
    if data["schema"] != 1:
        raise ValueError(f"Unknown schema in {file}")
    for host in data["hosts"]:
        if host["modId"] != "reterraforged":
            continue
        sources.add(data["addon"] + "@" + data["addonVersion"])
        for h in selected(host):
            if h["class"].startswith("raccoonman/reterraforged/") and "method" in h:
                for site in sites(h):
                    rows[site].add(data["addon"] + "/" + h["branch"])
if not rows:
    sys.exit("No RTF sites. Supply the pack manifests for both batches.")
with OUTPUT.open("w", encoding="utf-8", newline="\n") as out:
    print("# v1 phased", *sorted(sources), file=out)
    print("# owner method desc op target name desc ordinal count add-on/branch", file=out)
    for site, users in sorted(rows.items()):
        owner, method, _, op, _, name, sig, _ = site
        count = MULTIPLE.get((owner.rsplit("/", 1)[1], method, name or sig or op), 1)
        print(*site, count, ",".join(sorted(users)), sep="\t", file=out)
print(f"{len(rows)} sites written to {OUTPUT}")
