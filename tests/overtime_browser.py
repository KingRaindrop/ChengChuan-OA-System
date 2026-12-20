"""End-to-end overtime checks against an isolated installed pilot and synthetic H2 data."""
from datetime import date, timedelta

from playwright.sync_api import expect

if __package__:
    from .seal_browser import DESKTOP, MOBILE, OUTPUT, ROOT, run_in_isolated_browser
else:
    from seal_browser import DESKTOP, MOBILE, OUTPUT, ROOT, run_in_isolated_browser


def verify(page):
    errors = []
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.set_default_timeout(9000)
    page.goto(ROOT, wait_until="networkidle")
    find = page.locator
    expect(find(".hello")).to_be_visible()
    modal = find("dialog[open]")
    panel = find(".ot-root")
    form = panel.locator(".ot-form")
    detail = panel.locator(".ot-detail")
    OUTPUT.mkdir(exist_ok=True, parents=True)

    def nav(label="加班管理"):
        find("aside nav button").filter(has_text=label).click()
        expect(find(".page-heading h1")).to_have_text(label)

    def switch(seat, *, same=False):
        if find(".ot-hr").count():
            with page.expect_response("**/api/v1/workspace") as refreshed:
                find("select[name=hrDemo]").select_option(seat)
        else:
            find(".seat-button" if same else ".account").click()
            with page.expect_response("**/api/v1/workspace") as refreshed:
                modal.locator(f'[data-seat="{seat}"]').click()
        assert refreshed.value.ok
        data = refreshed.value.json()
        assert data["actor"]["assignmentId"] == seat
        expect(find(".ot-hr" if seat == "hr" else ".hello")).to_be_visible()
        return data

    def command(action, control=None, *, denied=None):
        # Do not copy session tokens into the test output or screenshots.
        if control is None:
            control = modal.locator(".actions .primary")
        with page.expect_response("**/api/v1/workspace") as refreshed:
            with page.expect_response("**/api/v1/actions/" + action) as response:
                control.click()
            result = response.value.json()
            if denied:
                assert response.value.status == 409 and result["code"] == denied
            elif action == "overtime.verify" and response.value.status == 409:
                # The 30 s scheduled check can win the race with the manual check.
                assert result["code"] == "CONFLICT"
            else:
                assert response.value.ok and result["ok"], (action, result.get("code"))
        assert refreshed.value.ok
        if not response.value.ok:
            expect(modal.get_by_role("alert")).to_be_visible()
            page.keyboard.press("Escape")
        expect(modal).to_have_count(0)
        return result.get("result"), refreshed.value.json()

    def record(data, key):
        return next(row for row in data["overtime"]["records"] if row["id"] == key)

    def task(data, key):
        return next(row for row in data["tasks"] if row["id"] == key)

    def select(key):
        panel.locator(f'[data-ot="{key}"]').click()
        expect(detail).to_have_attribute("data-ot-detail", key)

    def action(kind):
        panel.locator(f'[data-ot-action="{kind}"]').click()
        expect(modal).to_be_visible()

    def fit(width):
        page.set_viewport_size({"width": width, "height": MOBILE["height"]})
        page.evaluate("document.fonts.ready")
        expect(panel).to_be_visible()
        extra = page.evaluate("document.documentElement.scrollWidth - innerWidth")
        assert extra <= 1, (width, extra)
        if modal.count():
            assert modal.evaluate("d => d.scrollWidth <= d.clientWidth + 1"), width

    def capture(name, dimensions):
        page.set_viewport_size(dimensions)
        page.evaluate("window.scrollTo(0, 0)")
        page.evaluate("document.fonts.ready")
        expect(find(".snack")).to_have_count(0)
        expect(find("main .alert")).to_have_count(0)
        expect(modal).to_have_count(0)
        page.screenshot(path=str(OUTPUT / name), animations="disabled", full_page=False)

    def application(reason):
        form.locator("textarea[name=reason]").fill(reason)
        form.locator(".primary").click()
        expect(modal).to_contain_text(reason)

    def emergency(source, reason, *, link=False, denied=None):
        if link:
            nav("服务台")
            find(".cl-ticket button").filter(has_text=source).click()
            expect(form.locator("select[name=sourceId]")).to_have_value(source)
        else:
            nav()
            form.locator("[data-mode=EMERGENCY]").click()
            form.locator("select[name=sourceId]").select_option(source)
        expect(form.locator("[data-mode=EMERGENCY]")).to_have_attribute("aria-pressed", "true")
        expect(form.locator("input[name=start]")).not_to_be_editable()
        application(reason)
        result, data = command("overtime.apply", denied=denied)
        if denied:
            return data
        key = result["id"]
        r = record(data, key)
        assert r["mode"] == "EMERGENCY" and r["stage"] == "PENDING" and r["progress"] == "MANAGER"
        assert r["sourceId"] == source and r["reason"] == reason and task(data, key)["canWithdraw"]
        return key

    def decide(seat, key, *, operation="overtime.decide", approve=True):
        data = switch(seat)
        pending = task(data, key)
        assert pending["canDecide"]
        nav("审批中心")
        find(".task-line").filter(has_text=pending["title"]).click()
        if operation == "overtime.decide":
            expect(modal.locator(".ot-facts")).to_be_visible()
        modal.get_by_role("button", name="同意" if approve else "驳回", exact=True).click()
        result, data = command(operation)
        assert result["id"] == key and not task(data, key)["canDecide"]
        return data

    def verify_attendance(key, stage, minutes):
        first = decide("ma", key)
        assert record(first, key)["progress"] == "DIRECTOR"
        final = decide("dir", key)
        assert record(final, key)["stage"] in ("WAIT_VERIFY", stage)
        data = switch("a1")
        nav()
        select(key)
        if record(data, key)["canVerify"]:
            action("verify")
            _, data = command("overtime.verify")
        checked = record(data, key)
        assert checked["stage"] == stage and checked["verifiedMinutes"] == minutes
        assert checked["canSettle"] == (stage == "READY")
        return data

    # Only the current assignment's P0 evidence is offered. Risk checks still span both seats.
    original = switch("a1")
    assert {s["id"] for s in original["overtime"]["sources"]} == {"P0-a1-1", "P0-a1-2"}
    why = "设计部演示环境恢复与复测"
    full = emergency("P0-a1-1", why, link=True)
    other = switch("b1", same=True)
    assert original["actor"]["personId"] == other["actor"]["personId"]
    assert all(q["id"] != full for q in other["overtime"]["records"] + other["tasks"])
    refused = emergency("P0-b1-1", "同人跨岗重复申请", denied="OT_OVERLAP")
    assert all(q["id"] != full for q in refused["overtime"]["records"] + refused["tasks"])
    expect(panel).not_to_contain_text(why)
    assert why not in str(refused)
    checked = verify_attendance(full, "READY", 180)
    assert record(checked, full)["canComp"]
    capture("overtime-desktop.png", DESKTOP)
    action("COMP")
    fit(360)
    page.set_viewport_size(DESKTOP)
    _, data = command("overtime.settle")
    assert record(data, full)["stage"] == "COMP"
    assert data["time"]["compMinutes"] == data["overtime"]["compMinutes"] == 180
    assert data["time"]["availableMinutes"] == original["time"]["availableMinutes"]
    expect(detail.locator("[data-ot-action]")).to_have_count(0)

    # Credited minutes go to the separate time-off lot. Two managers sign one hold.
    panel.get_by_role("button", name="调休申请", exact=True).click()
    expect(find("select[name=leaveKind]")).to_have_value("COMP")
    expect(find('.time-form input[value="AM"]')).to_be_checked()
    day = (date.fromisoformat(data["time"]["businessDate"]) + timedelta(days=7)).isoformat()
    find(".time-form input[type=date]").fill(day)
    result, held = command("time.apply", find(".time-form .primary"))
    leave = result["id"]
    assert held["time"]["compHeldMinutes"] == 180 and held["time"]["compMinutes"] == 0
    assert task(held, leave)["title"] == "调休申请"
    first = decide("ma", leave, operation="time.decide")
    assert task(first, leave)["progress"] == "1/2"
    decide("mb", leave, operation="time.decide")
    after = switch("a1")
    assert after["time"]["compUsedMinutes"] == 180 and after["time"]["compHeldMinutes"] == 0
    assert after["time"]["availableMinutes"] == original["time"]["availableMinutes"]
    assert any(i["source"] == "LEAVE" and i["date"] == day for i in after["calendar"]["items"])

    # The shorter incident has 120 approved minutes and only 90 observed.
    private = "仅限产品组的演示复盘事项"
    partial = emergency("P0-a1-2", private)
    checked = verify_attendance(partial, "REVIEW", 90)
    assert "PARTIAL_PUNCH" in record(checked, partial)["flags"]
    expect(detail.locator("[data-ot-action=PAY]")).to_have_count(0)
    hr = switch("hr")
    assert set(hr) == {"actor", "demoActors", "serverTime", "tasks", "governance", "overtime", "overtimeAlerts"}
    assert not hr["tasks"] and private not in str(hr)
    entry = record(hr, partial)
    assert entry["canReview"] and not entry["reason"] and not entry["sourceId"] and not entry["period"]
    expect(find(".sidebar,.hello,.ot-form")).to_have_count(0)
    select(partial)
    expect(detail).to_contain_text("打卡仅覆盖部分时段")
    for locale in ("en-US", "zh-HK", "zh-TW", "zh-CN"):
        find("select[aria-label=Language]").select_option(locale)
        expect(find("html")).to_have_attribute("lang", locale)
        fit(360)
    capture("overtime-mobile.png", MOBILE)
    action("ACCEPT")
    expect(modal.locator(".primary")).to_be_disabled()
    modal.locator("textarea").fill("已核对现场记录，仅采纳有效交集")
    fit(360)
    _, hr = command("overtime.review")
    assert not hr["overtime"]["records"]
    page.set_viewport_size(DESKTOP)

    # Lock the original month first. A late payroll input must land in the next open period.
    director = switch("dir")
    old_period = director["overtime"]["openPeriod"]
    nav()
    action("close")
    closed, data = command("overtime.close")
    assert closed["id"] == old_period and not data["overtime"]["canClose"]
    period = data["overtime"]["openPeriod"]
    assert period > old_period
    ready = switch("a1")
    assert record(ready, partial)["stage"] == "READY"
    nav()
    select(partial)
    action("PAY")
    _, posted = command("overtime.settle")
    paid = record(posted, partial)
    assert paid["stage"] == "PAY" and paid["period"] == period
    assert sum(p["minutes"] for p in paid["parts"]) == 90
    assert record(posted, full)["period"] == old_period
    expect(detail.locator("[data-ot-action]")).to_have_count(0)

    # A future individual plan can be withdrawn. A batch for the released slot routes to the director.
    application("个人预申请撤回演示")
    plan, data = command("overtime.apply")
    key = plan["id"]
    assert record(data, key)["mode"] == "PLAN"
    select(key)
    detail.get_by_role("button", name="撤回申请", exact=True).click()
    modal.get_by_role("button", name="撤回申请", exact=True).click()
    _, data = command("overtime.decide")
    assert record(data, key)["stage"] == "WITHDRAWN"
    switch("ma")
    nav()
    form.locator("[data-mode=BATCH]").click()
    form.locator('input[name=seats][value=a1]').check()
    application("部门批次独立审批")
    batch, data = command("overtime.apply")
    assert len(batch["ids"]) == 1
    key = batch["ids"][0]
    assert record(data, key)["progress"] == "DIRECTOR" and not task(data, key)["canDecide"]
    rejected = decide("dir", key, approve=False)
    assert record(rejected, key)["stage"] == "REJECTED"
    assert not errors, errors
    print("Overtime browser passed: incident, cross-seat conflict, approval, attendance, HR, comp leave, payroll, close, withdrawal, batch, mobile.")


if __name__ == "__main__":
    run_in_isolated_browser(verify)
