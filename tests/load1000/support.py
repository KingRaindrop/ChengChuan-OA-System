"""One extra local 05 exercise for the support path. Only aggregate results leave the temporary fixture."""
import http.client
import json
import time
import uuid
from concurrent.futures import ThreadPoolExecutor

from company import BUNDLE, PEOPLE, run

if BUNDLE.name != "oas-pilot-05.zip":
    raise SystemExit("Use --pilot05 to exercise the 05 support desk")


def exercise(host):
    def call(path, token=None, data=None, key=None):
        headers = {"Content-Type": "application/json"}
        if token:
            headers["Authorization"] = "Bearer " + token
        if key:
            headers["Idempotency-Key"] = key
        conn = http.client.HTTPConnection("127.0.0.1", host.port, timeout=20)
        try:
            body = None if data is None else json.dumps(data).encode()
            conn.request("GET" if body is None else "POST", "/api/v1/" + path, body, headers)
            response = conn.getresponse()
            result = json.loads(response.read())
            assert response.status == 200, (path, response.status, result.get("code"))
            if "requestId" in result:
                assert result["requestId"] == response.getheader("X-Request-Id")
            return result
        finally:
            conn.close()

    def sign_in(seat):
        return call("demo/session", data={"assignmentId": seat})["token"]

    with ThreadPoolExecutor(max_workers=32) as pool:
        sessions = dict(zip(PEOPLE, pool.map(sign_in, PEOPLE)))
    refs = {seat: "LOCAL-" + str(uuid.uuid4()) for seat in PEOPLE}

    def submit(seat):
        return call("actions/collab.report", sessions[seat],
                    {"requestId": refs[seat], "code": "NETWORK_ERROR"}, refs[seat])

    with ThreadPoolExecutor(max_workers=48) as pool:
        start = time.perf_counter()
        originals = list(pool.map(submit, PEOPLE))
        elapsed = time.perf_counter() - start
        assert elapsed < 300 and all(not r["replayed"] for r in originals)
        assert len({r["result"]["id"] for r in originals}) == len(PEOPLE)
        again = list(pool.map(submit, PEOPLE))
        assert all(b["replayed"] and b["result"] == a["result"] for a, b in zip(originals, again))
    duty = sessions["mb"]
    view = call("support/monitor", duty)
    signals = [g for g in view["groups"] if g["code"] == "NETWORK_ERROR"]
    assert len(signals) == 1 and signals[0]["alert"] and signals[0]["count"] == len(PEOPLE)
    assert len(view["reports"]) == 50
    assert all(r["requestId"] in refs.values() and r["source"] == "CLIENT" for r in view["reports"])
    incident, = {r["incidentId"] for r in view["reports"]}
    for state in ["PROCESSING", "RESOLVED"]:
        call("actions/collab.progress", duty, {"id": incident, "state": state}, str(uuid.uuid4()))

    def confirm(pair):
        seat, result = pair
        receipt = result["result"]
        assert call("actions/support.confirm", sessions[seat], receipt, str(uuid.uuid4()))["result"] == receipt

    with ThreadPoolExecutor(max_workers=48) as pool:
        list(pool.map(confirm, zip(PEOPLE, originals)))
    host.stop()
    counts = host.db({
        "incidents": "SELECT count(*) FROM collab_incident WHERE category='DIAGNOSTIC' AND state='RESOLVED'",
        "confirmed": "SELECT count(*) FROM oa_diagnostic d JOIN collab_ticket t ON t.id=d.ticket_id WHERE t.confirmed_at IS NOT NULL",
        "reports": "SELECT count(*) FROM oa_audit WHERE event_type='collab.report' AND outcome='OK'",
        "replays": "SELECT count(*) FROM oa_audit WHERE event_type='collab.report' AND outcome='REPLAY'",
        "accepted": "SELECT count(*) FROM oa_audit WHERE event_type='support.confirm' AND outcome='OK'",
    })
    assert counts == dict(incidents=1, confirmed=1000, reports=1000, replays=1000, accepted=1000), counts
    print("Support burst passed with up to 48 workers.", counts, "Report phase seconds", round(elapsed, 3))


if __name__ == "__main__":
    run(exercise)
