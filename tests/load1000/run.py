"""Execute ten application-level workloads against an isolated copy of the local ZIP."""
import sys
import first, business, recovery, reconcile
from company import run
from meter import Meter
def run_all(h):
    m=Meter(h)
    try:
        for stage in (first, business, recovery, reconcile):
            stage.start(m)
    finally:
        m.done()
    if len(m.summary["rounds"])!=10 or not m.summary.get("db") or any(not c["passed"] for c in m.checks) or any(not r["valid"] for r in m.data):
        print("Review unexpected outcomes in results.json")
        sys.exit(1)
if __name__=="__main__":run(run_all)
