"""Recount archived rows offline. Optionally require a successful run of the local 05 ZIP."""
import argparse
import csv
import hashlib
import io
import json
import math
import sys
import zipfile
from collections import Counter
from pathlib import Path


def selected_package(pilot05):
    name = "oas-pilot-05.zip" if pilot05 else "oas-pilot-04.zip"
    archive = Path(__file__).resolve().parents[2] / "output" / name
    checksum = archive.with_suffix(".zip.sha256")
    if not archive.is_file() or not checksum.is_file():
        sys.exit(f"Missing {name} or its .sha256 file in {archive.parent}")
    digest = hashlib.sha256(archive.read_bytes()).hexdigest().upper()
    assert digest == checksum.read_text(encoding="utf8").split()[0].upper(), f"Wrong checksum for {name}"
    if pilot05:
        # Reject an older ZIP renamed to 05 even when its checksum file was regenerated.
        with zipfile.ZipFile(archive) as bundle:
            with zipfile.ZipFile(io.BytesIO(bundle.read("oas-pilot/lib/oas-pilot.jar"))) as jar:
                for resource in ("status-page.js", "status-page.css", "tokens.css"):
                    assert jar.getinfo("static/" + resource).file_size > 0, resource
    return archive, digest


def read_csv(path):
    with path.open(encoding="utf-8-sig",newline="") as stream:
        return list(csv.DictReader(stream))


def p99(seq):
    return round(sorted(seq)[math.ceil(.99*len(seq))-1],2)


def verified(path):
    data=json.loads((path/"results.json").read_text(encoding="utf8"))
    assert data["meta"]["complete"] and len(data["rounds"])==10, "Incomplete experiment"
    rows=read_csv(path/"requests.csv")
    checks=read_csv(path/"checks.csv")
    assert len(checks)==len(data["checks"])
    for c,stored in zip(checks,data["checks"]):
        assert {k:str(v) for k,v in stored.items()}==c
        assert (c["observed"]==c["expected"])==(c["passed"]=="True")
        if c["round"]=="0":
            assert c["observed"]==str(data["db"][c["name"]])
    outcomes=Counter()
    errors=Counter()
    rids=set()
    impacted=set()
    first_home=Counter()
    for r in rows:
        code=int(r["status"])
        if code:
            assert r["request_id"] and r["request_id"] not in rids
            rids.add(r["request_id"])
        if r["fault"]=="1":
            assert r["phase"]=="kill_inflight" and not code
            outcome="interrupted"
        elif r["valid"]!="1":
            outcome="unexpected"
            errors[(r["op"],r["code"])]+=1
            impacted.add(r["pid"])
        elif code==200:
            outcome="ok"
        else:
            assert 400<=code<500
            outcome="expected_refusals"
        outcomes[outcome]+=1
        if r["phase"]=="home":
            # Fixture order: a1, a2, b2, 972 round-robin employees, 20 managers, director, specialist roles.
            pid=int(r["pid"])
            cohort=("management" if pid<=996 else "specialist") if pid>975 else (
                "existing" if pid<=3 or (pid-4)%20<2 else "additional")
            first_home[cohort,code]+=1
    assert len(rows)==sum(t["total"]["n"] for t in data["rounds"])
    for num,t in enumerate(data["rounds"],1):
        group=[r for r in rows if int(r["round"])==num]
        agg=t["total"]
        assert num==t["round"] and len(group)==agg["n"]
        assert len({r["pid"] for r in group})==agg["actors"]==1000
        assert sum(r["status"]=="200" for r in group)==agg["ok"]
        assert sum(r["valid"]=="0" for r in group)==agg["unexpected"]
        assert sum(int(r["fault"]) for r in group)==agg["injected"]
        assert sum(r["valid"]=="1" and r["status"].startswith("4") for r in group)==agg["refused"]
        assert p99([float(r["ms"]) for r in group])==agg["p99"]
        assert p99([float(r["ms"])+float(r["wait_ms"]) for r in group])==agg["e2e_p99"]
        assert Counter(r["phase"] for r in group)=={p["label"]:p["n"] for p in t["phases"]}
    before={r["pid"]:r for r in rows if r["phase"] in ("kill_inflight","acknowledged")}
    after={r["pid"]:r for r in rows if r["phase"]=="retry_after"}
    assert before.keys()==after.keys() and len(before)==995
    assert sum(r["status"]=="200" for r in before.values())==data["meta"]["confirmed_before_restart"]
    unknown=Counter(after[pid]["replay"] for pid,r in before.items() if r["fault"]=="1")
    print(path.name, data["meta"]["variant"], len(rows),"requests",len(rids),"unique HTTP response IDs")
    print("  outcomes",dict(outcomes), "5xx",sum(r["status"].startswith("5") for r in rows))
    print("  home",dict(first_home),"unexpected",dict(errors), "affected people",len(impacted))
    print("  interrupted requests, retried with same keys: replayed",unknown["1"],"new",unknown["0"])
    print("  checks",len(checks),"offline",len(data["db"]),"failed",sum(c["passed"]!="True" for c in checks))
    print("  rounds with unexpected responses",[t["round"] for t in data["rounds"] if t["total"]["unexpected"]])
    return data,rows


if __name__=="__main__":
    if not __debug__:
        sys.exit("Assertions are required. Run without -O.")
    parser=argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--pilot05", action="store_true",
                        help="Require matching local 05 ZIP, passing checks and an observed in-flight interruption")
    parser.add_argument("folders", nargs="+", type=Path, metavar="result-dir")
    args=parser.parse_args()
    sets=[verified(folder) for folder in args.folders]
    if args.pilot05:
        archive,sha=selected_package(True)
        for data,rows in sets:
            meta=data["meta"]
            assert meta["sha256"]==sha and meta["variant"]=="packaged", "Not a run of the selected 05 ZIP"
            assert meta.get("interrupted_after_send",0)>0, "No interrupted request after transmission"
            assert data["db"] and data["checks"] and all(c["passed"] for c in data["checks"]), "Failed checks"
            assert data["db"]["server_diagnostics"] == sum(r["status"].startswith("4") for r in rows)
            assert data["db"]["uncorrelated_diagnostics"] == data["db"]["unsolicited_tickets"] == 0
            assert all(r["valid"]=="1" for r in rows), "Unexpected response"
            print("Verified successful packaged run",archive.name,sha)
    if len(sets)==2:
        (a,rows),(b,other)=sets
        assert a["meta"]["sha256"]==b["meta"]["sha256"] and a["meta"]["fixture"]==b["meta"]["fixture"]
        key=lambda r:tuple(r[c] for c in ("round","phase","pid","seq","op"))
        assert list(map(key,rows))==list(map(key,other))
        print("Matched ordered request plans and base package. This consistency check does not certify a release.")
