"""Local browser coverage for administration, scoped training, personal portal and ERP simulation."""
from contextlib import nullcontext
from datetime import datetime, timedelta, timezone

from playwright.sync_api import expect

if __package__:
    from .seal_browser import ROOT, run_in_isolated_browser
else:
    from seal_browser import ROOT, run_in_isolated_browser


def verify(page):
    page.set_default_timeout(10000)
    errors, external = [], []
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.on("request", lambda req: external.append(req.resource_type)
            if req.url.startswith(("http:", "https:")) and not req.url.startswith(ROOT) else None)
    page.goto(ROOT, wait_until="networkidle")
    find = page.locator
    expect(find(".hello")).to_be_visible()
    modal = find("dialog[open]")
    panel = find(".gov-root")
    team = find('[data-widget="team"]')
    schedule = find(".home-grid .schedule")
    restricted = find(".cl-ticket").filter(has_text="管理复盘")

    def nav(label):
        find(f'aside nav button[title="{label}"]').click()
        if label == "工作台":
            expect(find(".hello")).to_be_visible()
        else:
            expect(find(".page-heading h1")).to_have_text(label)

    def module(name):
        if not panel.count():
            nav("集团服务")
        tab = panel.locator(f'button[data-module="{name}"]')
        tab.click()
        expect(tab).to_have_attribute("aria-pressed", "true")

    def row(key):
        return panel.locator(f'[data-entry="{key}"]')

    def switch(seat, same_person=False):
        find(".seat-button" if same_person else ".account").click()
        with page.expect_response("**/api/v1/workspace") as response:
            modal.locator(f'[data-seat="{seat}"]').click()
        assert response.value.ok
        data = response.value.json()
        assert data["actor"]["assignmentId"] == seat
        expect(find(".hello")).to_be_visible()
        return data

    def submit(control, action, rejected=None):
        status = 200 if rejected is None else rejected[0]
        refresh = page.expect_response("**/api/v1/workspace") if status in (200, 409) else nullcontext()
        with refresh as refreshed:
            with page.expect_response("**/api/v1/actions/" + action) as response:
                control.click()
            payload = response.value.json()
            assert response.value.status == status, (action, response.value.status, payload.get("code"))
        if rejected:
            assert payload["code"] == rejected[1], (action, payload["code"])
            expect(modal.locator('[role="alert"]')).to_be_visible()
            modal.get_by_role("button", name="取消", exact=True).click()
            expect(modal).to_have_count(0)
            return None
        assert refreshed.value.ok and payload["ok"]
        expect(modal).to_have_count(0)
        return payload["result"]["id"], refreshed.value.json()

    def act(key, name, rejected=None, **fields):
        action = "gov." + name
        row(key).locator(f'[data-action="{action}"]').click()
        expect(modal.locator("input[name]")).to_have_count(len(fields))
        for field, value in fields.items():
            modal.locator(f'input[name="{field}"]').fill(str(value))
        return submit(modal.locator(".primary"), action, rejected)

    def entry(data, key):
        return next(r for r in data["governance"]["entries"] if r["id"] == key)

    def hidden(data, *keys):
        assert not set(keys).intersection(r["id"] for r in data["governance"]["entries"])

    def docs(data):
        return [d["id"] for d in data["collab"]["documents"] if d["classification"] == "RESTRICTED"]

    def training(manager):
        nav("部门文档")
        expect(restricted).to_have_count(0)
        shortcut = find('[data-open="compliance"]')
        if shortcut.count():
            shortcut.click()
            expect(panel.locator('[data-module="COMPLIANCE"]')).to_have_attribute("aria-pressed", "true")
        else:
            module("COMPLIANCE")
        item = panel.locator('[data-entry^="SEC-01."]')
        policy = item.get_attribute("data-entry")
        expect(item).to_have_attribute("data-state", "OPEN")
        _, signed = act(policy, "sign")
        assert not docs(signed) and entry(signed, policy)["state"] == "PENDING"
        _, failed = act(policy, "exam", answer="A")
        assert not docs(failed) and entry(failed, policy)["state"] == "PENDING"
        _, passed = act(policy, "exam", answer="B")
        assert entry(passed, policy)["state"] == "DONE"
        expect(item.locator("[data-action]")).to_have_count(0)
        nav("部门文档")
        if manager:
            assert docs(passed) == ["review-ma"]
            expect(restricted).to_have_count(1)
            _, previewed = submit(restricted.get_by_role("button", name="在线预览"), "collab.preview")
            doc = previewed["collab"]["preview"]
            assert doc["id"] == "review-ma" and "ma" in doc["watermark"]
            expect(find(".cl-reader .cl-mark")).to_contain_text("沈清和")
            expect(find(".cl-reader p")).to_contain_text("跨岗交接")
        else:
            assert not docs(passed) and "preview" not in passed["collab"]
            expect(restricted).to_have_count(0)
        return policy

    def expense(key, cents, number):
        _, filed = act(key, "expense", amountCents=cents, invoiceNo=number)
        booking = entry(filed, key)
        assert booking["state"] == "CLOSED" and not booking["actions"]
        tasks = [t for t in filed["tasks"] if t["kind"] == "EXPENSE" and key in t["title"]]
        assert len(tasks) == 1 and tasks[0]["own"] and tasks[0]["status"] == "PENDING"
        expense_id = tasks[0]["id"]
        assert expense_id in booking["detail"]
        info = filed["finance"]["details"][expense_id]
        assert info["amountCents"] == cents and info["invoiceTail"] == number[-4:]
        assert number not in str(filed)
        return expense_id

    # The acknowledgement and passing grade never grant the underlying role.
    training(manager=True)
    module("PORTAL")
    expect(row("BI-A")).to_contain_text("离线")
    expect(row("BI-B")).to_have_count(0)
    expect(row("ERP-LAB")).to_have_count(0)
    assert ("ERP-LAB" not in panel.inner_text())
    employee = switch("a1")
    hidden(employee, "BI-A", "BI-B", "ERP-LAB")
    policy = training(manager=False)
    module("PORTAL")
    _, changed = act("team", "toggle")
    assert changed["governance"]["layout"] == ["schedule"]
    nav("工作台")
    expect(team).to_have_count(0)
    expect(schedule).to_be_visible()
    module("PORTAL")
    act("schedule", "toggle")
    nav("工作台")
    expect(team).to_have_count(0)
    expect(schedule).to_have_count(0)
    alternate = switch("b1", same_person=True)
    assert employee["actor"]["personId"] == alternate["actor"]["personId"]
    assert entry(alternate, policy)["state"] == "OPEN"
    assert set(alternate["governance"]["layout"]) == {"team", "schedule"}
    expect(team).to_be_visible()
    expect(schedule).to_be_visible()
    owner = switch("a1", same_person=True)
    assert owner["governance"]["layout"] == []
    module("PORTAL")
    act("team", "toggle")
    act("schedule", "toggle")
    nav("工作台")
    expect(team).to_be_visible()
    expect(schedule).to_be_visible()

    # Use the server's Shanghai wall clock. Current bookings can be checked in immediately.
    now = datetime.fromisoformat(owner["serverTime"].replace("Z", "+00:00")).astimezone(timezone(timedelta(hours=8)))
    interval = {"start": (now - timedelta(minutes=2)).strftime("%Y-%m-%dT%H:%M"),
                "end": (now + timedelta(hours=2)).strftime("%Y-%m-%dT%H:%M")}
    module("ADMIN")
    act("VISIT", "book", (403, "FORBIDDEN"), visitor="V099", zone="SH-LOBBY", **interval)
    act("VISIT", "book", (403, "FORBIDDEN"), visitor="V001", zone="SH-ROOM", **interval)
    act("HOST", "book", (400, "INVALID_INPUT"), amountCents=50001, gift="KIT", **interval)
    visit, _ = act("VISIT", "book", visitor="V001", zone="SH-LOBBY", **interval)
    car, _ = act("CAR", "book", purpose="项目展示样品运送", **interval)
    host, booked = act("HOST", "book", amountCents=26000, gift="KIT", **interval)
    for key in (car, visit, host):
        assert entry(booked, key)["state"] == "PENDING" and [a["code"] for a in entry(booked, key)["actions"]] == ["gov.withdraw"]
    other = switch("b1", same_person=True)
    hidden(other, car, visit, host)
    module("ADMIN")
    act("CAR", "book", (409, "CONFLICT"), purpose="另一个部门的重叠行程", **interval)
    expect(panel).not_to_contain_text("项目展示样品运送")
    hidden(switch("mb"), car, visit, host)
    manager = switch("ma")
    hidden(manager, "ERP-LAB")
    module("ADMIN")
    for key in (car, visit, host):
        assert entry(manager, key)["todo"]
        _, result = act(key, "authorize")
        assert entry(result, key)["state"] == "ACTIVE"
    approved = switch("a1")
    assert "DEMO-" in entry(approved, visit)["detail"]
    module("ADMIN")
    _, inside = act(visit, "enter")
    assert [a["code"] for a in entry(inside, visit)["actions"]] == ["gov.exit"]
    _, outside = act(visit, "exit")
    assert entry(outside, visit)["state"] == "DONE" and not entry(outside, visit)["actions"]
    _, returned = act(car, "returnCar", km=42)
    assert "42 km" in entry(returned, car)["detail"]
    vehicle_expense = expense(car, 3200, "TRIP000123")
    _, hosted = act(host, "hosted")
    assert "KIT" in entry(hosted, host)["detail"]
    act(host, "expense", (400, "INVALID_INPUT"), amountCents=26001, invoiceNo="HOST000234")
    act(host, "expense", (409, "INVOICE_TAKEN"), amountCents=24000, invoiceNo="TRIP000123")
    reception_expense = expense(host, 24000, "HOST000234")
    assert vehicle_expense != reception_expense
    other = switch("b1", same_person=True)
    hidden(other, car, visit, host)
    assert not {vehicle_expense, reception_expense}.intersection(other["finance"]["details"])
    module("ADMIN")
    replacement, _ = act("CAR", "book", purpose="归还后重新预约", **interval)
    switch("mb")
    module("ADMIN")
    _, rejected = act(replacement, "reject")
    assert entry(rejected, replacement)["state"] == "CLOSED"
    reviewer = switch("ma")
    nav("审批中心")
    for booking, key in ((car, vehicle_expense), (host, reception_expense)):
        assert any(t["canDecide"] and t["id"] == key for t in reviewer["tasks"])
        find(".task-line").filter(has_text=booking).click()
        modal.get_by_role("button", name="同意", exact=True).click()
        result, accepted = submit(modal.locator(".actions .primary"), "finance.decide")
        assert result == key and any(t["id"] == key and t["status"] == "APPROVED" for t in accepted["tasks"])

    # Only the designated director can toggle the local connector or issue the one sample event.
    director = switch("dir")
    assert entry(director, "ERP-LAB")["state"] == "ACTIVE"
    module("ACCESS")
    erp = row("ERP-LAB")
    expect(erp).to_contain_text("voucher.ready")
    _, disabled = act("ERP-LAB", "disable")
    assert entry(disabled, "ERP-LAB")["state"] == "BLOCKED"
    expect(erp.locator('[data-action="gov.probe"]')).to_have_count(0)
    act("ERP-LAB", "enable")
    _, sent = act("ERP-LAB", "probe")
    assert "已登记 LAB-001" in entry(sent, "ERP-LAB")["detail"]
    expect(erp.locator('[data-action="gov.probe"]')).to_have_count(0)
    act("ERP-LAB", "disable")
    act("ERP-LAB", "enable")
    expect(erp.locator('[data-action="gov.probe"]')).to_have_count(0)
    hidden(switch("ma"), "ERP-LAB")
    assert not errors, errors
    assert not external, external
    print("Administration passed: compliance, portal, visit, vehicle conflict, reception, expense links and local ERP.")


if __name__ == "__main__":
    run_in_isolated_browser(verify)

