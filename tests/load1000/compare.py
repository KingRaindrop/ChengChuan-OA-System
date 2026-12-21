"""Compare two completed packaged runs offline without changing any application class."""
import sys
from pathlib import Path

from verify import verified


def summary(run):
    data, rows = run
    home = [row for row in rows if row["phase"] == "home"]
    passed = sum(
        r["total"]["unexpected"] == 0
        and all(c["passed"] for c in data["checks"] if c["round"] == r["round"])
        for r in data["rounds"]
    )
    print("  package", data["meta"]["sha256"], "passed rounds", passed,
          "home", sum(row["valid"] == "1" and row["status"] == "200" for row in home),
          "of", len(home), "unexpected", sum(row["valid"] == "0" for row in rows))
    return (passed == 10 and all(c["passed"] for c in data["checks"])
            and data["meta"].get("interrupted_after_send", 0) > 0)


if __name__ == "__main__":
    if not __debug__ or len(sys.argv) != 3:
        sys.exit("python compare.py <baseline-dir> <candidate-dir>")
    before, after = (verified(Path(folder)) for folder in sys.argv[1:])
    a, b = before[0]["meta"], after[0]["meta"]
    assert a["variant"] == b["variant"] == "packaged", "Use unmodified packages only"
    assert a["fixture"] == b["fixture"] and a["seed"] == b["seed"], "Fixture mismatch"

    def plan(rows):
        return [(r["round"], r["phase"], r["pid"], r["seq"], r["op"]) for r in rows]

    assert plan(before[1]) == plan(after[1]), "Different request plans"
    print("Matched ordered requests. The crash timing and package versions may differ.")
    summary(before)
    if not summary(after):
        sys.exit("Candidate has unsuccessful checks or no verified in-flight interruption")
