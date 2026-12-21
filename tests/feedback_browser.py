"""Local feedback, report replay, duty monitor and service desk lifecycle checks."""
from uuid import UUID

from playwright.sync_api import expect

if __package__:
    from .seal_browser import ROOT, run_in_isolated_browser
else:
    from seal_browser import ROOT, run_in_isolated_browser


def verify(page):
    page.set_default_timeout(8000)
    find = page.locator
    api = ROOT + "api/v1/"
    home, report = api + "workspace", api + "actions/collab.report"
    errors, reports = [], []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.on("request", lambda req: reports.append(req) if req.url == report else None)
    marker = "untrusted-response-721"
    draft = "日程草稿不得附在工单"

    def verify_id(value, prefix=""):
        assert value.startswith(prefix)
        assert str(UUID(value[len(prefix):])) == value[len(prefix):]

    def switch(seat):
        find(".account").click()
        with page.expect_response(home) as refreshed:
            find(f'dialog [data-seat="{seat}"]').click()
        data = refreshed.value.json()
        assert data["actor"]["assignmentId"] == seat
        expect(find(".hello")).to_be_visible()
        return data["collab"]

    def desk():
        find('aside nav button[title="服务台"]').click()
        expect(find(".page-heading h1")).to_have_text("服务台")

    def row(key):
        return find(".cl-ticket").filter(has_text=key)

    def progress(key, label, action, payload):
        with page.expect_response(home) as refreshed, page.expect_response(api + "actions/" + action) as result:
            row(key).get_by_role("button", name=label, exact=True).click()
        assert result.value.ok and result.value.json()["result"]["id"] == key
        assert result.value.request.post_data_json == {"id": key, **payload}
        assert refreshed.value.ok
        return refreshed.value.json()["collab"]

    # Authenticate only after the standalone HTML error page has served a real 404.
    page.context.grant_permissions(["clipboard-read", "clipboard-write"], origin=ROOT.rstrip("/"))
    missing = page.goto(ROOT + "missing-feedback-page?detail=" + marker)
    assert missing.status == 404 and "no-store" in missing.headers["cache-control"]
    request_id = missing.headers["x-request-id"]
    verify_id(request_id)
    expect(find("#request-id")).to_have_text(request_id)
    assert marker not in missing.text()
    find("#language").select_option("en-US")
    expect(find("#headline")).to_have_text("Page not found")
    find("#language").select_option("zh-CN")
    find("#copy-id").click()
    expect(find("#feedback")).to_contain_text("已复制")
    assert page.evaluate("() => navigator.clipboard.readText()") == request_id

    # A disconnected client and an untrusted gateway have no server-issued request ID.
    fallback = find(".oa-feedback.loading")
    page.route(home, lambda route: route.abort("internetdisconnected"), times=1)
    find("#back-home").click()
    expect(fallback).to_contain_text("连接中断")
    local_id = fallback.locator(".fb-reference code").inner_text()
    verify_id(local_id, "LOCAL-")
    page.route(home, lambda route: route.fulfill(status=502, json={
        "requestId": marker, "code": marker, "message": marker, "trace": marker,
    }), times=1)
    fallback.locator(".fb-retry").click()
    expect(fallback).to_contain_text("HTTP 502")
    gateway_id = fallback.locator(".fb-reference code").inner_text()
    verify_id(gateway_id, "LOCAL-")
    assert local_id != gateway_id and marker not in page.content()
    with page.expect_response(home) as workspace:
        fallback.locator(".fb-retry").click()
    assert workspace.value.ok and not workspace.value.json()["collab"]["canMonitor"]
    expect(find(".hello")).to_be_visible()
    assert not reports, "An error triggered an unsolicited report"

    # A zero-length event is rejected by the real service. Its draft stays in the modal.
    find(".schedule .add").click()
    modal = find("dialog[open]")
    modal.locator('input[name="title"]').fill(draft)
    modal.locator('input[name="end"]').fill(modal.locator('input[name="start"]').input_value())
    with page.expect_response(api + "actions/calendar.add") as invalid:
        modal.locator("form .primary").click()
    response = invalid.value
    assert response.status == 400 and response.json()["code"] == "INVALID_INPUT"
    rid = response.headers["x-request-id"]
    verify_id(rid)
    assert response.json()["requestId"] == rid and draft not in response.text()
    feedback = modal.locator(".oa-feedback.modal-error")
    expect(feedback.locator(".fb-reference code")).to_have_text(rid)
    expect(feedback).not_to_contain_text(draft)
    feedback.locator(".fb-copy").click()
    expect(feedback.locator(".fb-copy")).to_contain_text("已复制")
    assert page.evaluate("() => navigator.clipboard.readText()") == rid
    assert not reports

    # Drop the acknowledgement after the support transaction commits. The second click
    # must replay it without sending form fields, a stack trace or an additional ticket.
    committed = []

    def drop_receipt(route):
        committed.append(route.fetch().json())
        route.fulfill(status=200, content_type="application/json", body='{"ok":')

    page.route(report, drop_receipt, times=1)
    feedback.locator(".fb-report").click()
    expect(feedback.locator(".fb-report-error")).to_be_visible()
    assert len(committed) == 1 and committed[0]["ok"] and not committed[0]["replayed"]
    ticket = committed[0]["result"]["id"]
    verify_id(ticket, "SR-")
    expect(feedback.locator(".fb-reference code")).to_have_text(rid)
    with page.expect_response(home) as updated, page.expect_response(report) as replay:
        feedback.locator(".fb-report").click()
    receipt = replay.value.json()
    assert replay.value.ok and receipt["replayed"] and receipt["result"]["id"] == ticket
    assert any(t["id"] == ticket for t in updated.value.json()["collab"]["tickets"])
    assert len(reports) == 2 and all(req.post_data_json == {"requestId": rid} for req in reports)
    keys = [req.header_value("idempotency-key") for req in reports]
    assert keys[0] and keys[0] == keys[1]
    expect(feedback.locator(".fb-ticket code")).to_have_text(ticket)
    expect(feedback.locator(".fb-report, .fb-report-error")).to_have_count(0)
    expect(modal.locator('input[name="title"]')).to_have_value(draft)
    page.keyboard.press("Escape")
    desk()
    expect(find(".support-monitor")).to_have_count(0)
    expect(row(ticket)).to_contain_text("已受理")

    # Client-only reports use a local correlation ID and one fixed enum value.
    find(".brand").click()
    find(".schedule .add").click()
    modal.locator('input[name="title"]').fill(draft)
    page.route(api + "actions/calendar.add", lambda route: route.abort("internetdisconnected"), times=1)
    modal.locator("form .primary").click()
    client_id = feedback.locator(".fb-reference code").inner_text()
    verify_id(client_id, "LOCAL-")
    assert client_id not in (local_id, gateway_id) and len(reports) == 2
    with page.expect_response(home) as updated, page.expect_response(report) as client:
        feedback.locator(".fb-report").click()
    assert client.value.ok
    assert client.value.request.post_data_json == {"requestId": client_id, "code": "NETWORK_ERROR"}
    client_ticket = client.value.json()["result"]["id"]
    verify_id(client_ticket, "SR-")
    assert client_ticket != ticket
    assert any(t["id"] == client_ticket for t in updated.value.json()["collab"]["tickets"])
    expect(feedback.locator(".fb-ticket code")).to_have_text(client_ticket)
    page.keyboard.press("Escape")

    # The duty seat sees sanitized diagnostics and the incident, not the reporter's draft.
    duty = switch("mb")
    assert duty["canMonitor"]
    assert not any(t["id"] in (ticket, client_ticket) for t in duty["tickets"])
    expect(find(".oa-feedback")).to_have_count(0)
    desk()
    monitor = find(".support-monitor")
    expect(monitor.locator(".sm-stats")).to_be_visible()
    search = monitor.get_by_role("searchbox")
    entry = monitor.locator(".sm-report")
    search.fill(client_id)
    expect(entry).to_have_count(1)
    for text in (client_id, "NETWORK_ERROR", "客户端自报"):
        expect(entry).to_contain_text(text)
    search.fill(rid)
    expect(entry).to_have_count(1)
    for text in (rid, "INVALID_INPUT", "HTTP 400", "服务端记录"):
        expect(entry).to_contain_text(text)
    expect(monitor).not_to_contain_text(draft)
    expect(monitor).not_to_contain_text(marker)
    incident = entry.locator(".sm-reference code").last.inner_text()
    verify_id(incident, "INC-")
    cases = [i for i in duty["incidents"] if i["id"] == incident]
    assert len(cases) == 1 and cases[0]["reports"] == 1 and cases[0]["category"] == "DIAGNOSTIC"
    progress(incident, "接单", "collab.progress", {"state": "PROCESSING"})
    expect(row(incident)).to_contain_text("处理中")
    progress(incident, "标记恢复", "collab.progress", {"state": "RESOLVED"})
    expect(row(incident)).to_have_count(0)

    mine = switch("ma")
    assert not mine["canMonitor"]
    tickets = [t for t in mine["tickets"] if t["incidentId"] == incident]
    assert len(tickets) == 1 and tickets[0]["id"] == ticket and tickets[0]["state"] == "RESOLVED"
    desk()
    expect(find(".support-monitor")).to_have_count(0)
    expect(row(ticket)).to_contain_text("待验收")
    closed = progress(ticket, "验收通过", "collab.confirm", {})
    assert next(t["state"] for t in closed["tickets"] if t["id"] == ticket) == "CLOSED"
    expect(row(ticket)).to_contain_text("已确认")
    assert len(reports) == 3 and not errors, errors
    print("Feedback browser passed: 404, offline/502, redaction, replay, duty handling and confirmation.")


if __name__ == "__main__":
    run_in_isolated_browser(verify)
