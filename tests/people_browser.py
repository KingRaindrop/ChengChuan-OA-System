"""Exercise asset custody, dual-assignment scoring and exit in an isolated, disposable pilot."""
from playwright.sync_api import expect

if __package__:
    from .seal_browser import DESKTOP, MOBILE, OUTPUT, ROOT, run_in_isolated_browser
else:
    from seal_browser import DESKTOP, MOBILE, OUTPUT, ROOT, run_in_isolated_browser


def verify(page):
    errors = []

    def enter(tab):
        tab.on("pageerror", lambda err: errors.append(str(err)))
        tab.set_default_timeout(9000)
        tab.goto(ROOT, wait_until="networkidle")
        expect(tab.locator(".hello")).to_be_visible()

    enter(page)
    find = page.locator
    modal = find("dialog[open]")
    panel = find(".gov-root")

    def switch(seat, *, same=False, tab=page):
        if tab.locator(".ot-hr").count():
            with tab.expect_response("**/api/v1/workspace") as response:
                tab.locator("select[name=hrDemo]").select_option(seat)
        else:
            tab.locator(".seat-button" if same else ".account").click()
            with tab.expect_response("**/api/v1/workspace") as response:
                tab.locator(f'dialog [data-seat="{seat}"]').click()
        assert response.value.ok
        data = response.value.json()
        assert data["actor"]["assignmentId"] == seat
        expect(tab.locator(".ot-hr" if seat == "hr" else ".hello")).to_be_visible()
        return data

    def nav(label):
        find("aside nav button").filter(has_text=label).click()
        expect(find(".page-heading h1")).to_have_text(label)

    def module(name):
        if not panel.count():
            if find(".ot-hr").count():
                find('[data-workspace="governance"]').click()
            else:
                nav("集团服务")
        button = panel.locator(f'[data-module="{name}"]')
        button.click()
        expect(button).to_have_attribute("aria-pressed", "true")

    def entry(data, key):
        return next(i for i in data["governance"]["entries"] if i["id"] == key)

    def hidden(data, key):
        assert all(i["id"] != key for i in data["governance"]["entries"])

    def row(key):
        return panel.locator(f'[data-entry="{key}"]')

    def command(code, button):
        with page.expect_response("**/api/v1/workspace") as updated:
            with page.expect_response("**/api/v1/actions/" + code) as response:
                button.click()
            result = response.value.json()
            assert response.value.ok and result["ok"], (code, result.get("code"))
        assert updated.value.ok
        expect(modal).to_have_count(0)
        return result["result"]["id"], updated.value.json()

    def prompt(key, action):
        row(key).locator(f'[data-action="people.{action}"]').click()
        expect(modal).to_be_visible()

    def act(key, action, **fields):
        prompt(key, action)
        expect(modal.locator("input[name]")).to_have_count(len(fields))
        if fields:
            expect(modal.locator(".primary")).to_be_disabled()
        for field, value in fields.items():
            modal.locator(f'input[name="{field}"]').fill(str(value))
        result, data = command("people." + action, modal.locator(".primary"))
        assert result == ("FA-003" if action == "card" else key)
        return data

    # Acquire a second item and request a move before the custodian has handed it over.
    a = switch("a1")
    assert entry(a, "FA-001")["state"] == "ACTIVE"
    hidden(a, "FA-004")
    module("ASSET")
    act("FA-002", "claim")
    moving = act("FA-001", "transfer")
    assert "调拨待确认" in entry(moving, "FA-001")["title"]
    other = switch("b1", same=True)
    assert a["actor"]["personId"] == other["actor"]["personId"]
    hidden(other, "FA-001")
    hidden(other, "FA-002")
    assert entry(other, "FA-004")["state"] == "OPEN"
    director = switch("dir")
    module("TODO")
    for key in ("WMS-003", "FA-001", "FA-002"):
        assert entry(director, key)["todo"]
        expect(row(key)).to_be_visible()
    expect(row("FA-004")).to_have_count(0)
    module("ASSET")
    expect(row("WMS-003")).to_contain_text("到货已验收")
    expect(row("FA-001")).to_contain_text("调拨待确认")
    expect(row("FA-002")).to_contain_text("待交付")
    expect(row("FA-004")).to_contain_text("在库")
    OUTPUT.mkdir(exist_ok=True, parents=True)
    page.evaluate("window.scrollTo(0,0)")
    page.evaluate("document.fonts.ready")
    expect(find(".snack, main .alert")).to_have_count(0)
    page.screenshot(path=str(OUTPUT / "people-desktop.png"), animations="disabled")
    page.set_viewport_size(MOBILE)
    assert page.evaluate("document.documentElement.scrollWidth <= innerWidth + 1")
    page.set_viewport_size(DESKTOP)
    act("WMS-003", "card")
    act("FA-002", "issue")
    moved = act("FA-001", "move")
    assert "SH-B08" in entry(moved, "FA-001")["detail"]
    assert entry(moved, "FA-003")["state"] == "OPEN"
    hidden(moved, "WMS-003")
    other = switch("b1")
    assert entry(other, "FA-001")["state"] == "ACTIVE"
    assert "b1" in entry(other, "FA-001")["detail"]
    worker = switch("a1", same=True)
    hidden(worker, "FA-001")

    # An open service ticket blocks transfer and restocking until IT resolves the fault.
    module("ASSET")
    repair = act("FA-002", "repair")
    assert any(ticket["category"] == "EQUIPMENT" for ticket in repair["collab"]["tickets"])
    expect(row("FA-002")).to_contain_text("服务台维修中")
    expect(row("FA-002").locator('[data-action="people.transfer"]')).to_have_count(0)
    act("FA-002", "returnAsset")
    switch("dir")
    module("ASSET")
    quarantine = act("FA-002", "accept")
    assert "送修隔离" in entry(quarantine, "FA-002")["title"]
    assert not entry(quarantine, "FA-002")["actions"]
    switch("mb")
    nav("服务台")
    repair_row = find(".cl-ticket").filter(has_text="IT · 设备报修")
    command("collab.progress", repair_row.get_by_role("button", name="接单", exact=True))
    command("collab.progress", repair_row.get_by_role("button", name="标记恢复", exact=True))
    switch("dir")
    module("ASSET")
    expect(row("FA-002")).to_contain_text("待复验入库")
    restocked = act("FA-002", "restock")
    assert entry(restocked, "FA-002")["state"] == "OPEN"

    # Both managers see their own weight and score only. HR receives progress and the final total.
    ma = switch("ma")
    hidden(ma, "PERF-B")
    assert "60%" in entry(ma, "PERF-A")["detail"]
    module("PERFORMANCE")
    prompt("PERF-A", "score")
    modal.locator("input[name=score]").fill("95.5")
    expect(modal.locator(".primary")).to_be_disabled()
    modal.locator("input[name=score]").fill("92")
    _, ma = command("people.score", modal.locator(".primary"))
    assert "92 分" in entry(ma, "PERF-A")["detail"] and not entry(ma, "PERF-A")["actions"]
    hr = switch("hr")
    module("PERFORMANCE")
    assert "1/2" in entry(hr, "PERF-P1")["detail"]
    expect(row("PERF-P1").locator("[data-action]")).to_have_count(0)
    hidden(hr, "PERF-A")
    mb = switch("mb")
    hidden(mb, "PERF-A")
    assert "40%" in entry(mb, "PERF-B")["detail"] and "92 分" not in entry(mb, "PERF-B")["detail"]
    module("PERFORMANCE")
    act("PERF-B", "score", score=83)
    switch("hr")
    module("PERFORMANCE")
    sealed = act("PERF-P1", "archive")
    assert "88.40" in entry(sealed, "PERF-P1")["detail"]
    module("ACCESS")

    # Keep two independent browser sessions alive. Freeze only this disposable database.
    tabs = [page.context.browser.new_page(viewport=DESKTOP, locale="zh-CN", timezone_id="Asia/Shanghai")
            for _ in range(2)]
    try:
        for tab, seat in zip(tabs, ("a1", "b1")):
            enter(tab)
            switch(seat, tab=tab)
        prompt("EXIT-P1", "freeze")
        expect(modal).to_contain_text("不可撤销")
        modal.locator("input[name=empNo]").fill("BAD")
        with page.expect_response("**/api/v1/actions/people.freeze") as invalid:
            modal.locator(".primary").click()
        assert invalid.value.status == 400 and invalid.value.json()["code"] == "INVALID_INPUT"
        expect(modal.get_by_role("alert")).to_be_visible()
        modal.locator("input[name=empNo]").fill("SH01351")
        _, frozen = command("people.freeze", modal.locator(".primary"))
        assert not {"a1", "b1"} & {a["assignmentId"] for a in frozen["demoActors"]}
        assert entry(frozen, "EXIT-P1")["state"] == "BLOCKED"
        expect(row("EXIT-P1")).to_contain_text("待验收设备 1 件")
        expect(row("EXIT-P1").locator('[data-action="people.clear"]')).to_have_count(0)
        for tab in tabs:
            if tab.locator(".hello").count():
                with tab.expect_response("**/api/v1/workspace") as rejected:
                    tab.get_by_role("button", name="刷新", exact=True).click()
                assert rejected.value.status == 401
            expect(tab.locator(".loading")).to_contain_text("会话已过期")
            expect(tab.locator(".hello,.sidebar")).to_have_count(0)
            assert tab.evaluate("sessionStorage.getItem('oa-pilot-token') === null")
    finally:
        for tab in tabs:
            tab.close()

    switch("dir")
    module("ASSET")
    expect(row("FA-001")).to_contain_text("归还待验收")
    accepted = act("FA-001", "accept")
    assert entry(accepted, "FA-001")["state"] == "OPEN"
    assert "SH01351" not in entry(accepted, "FA-001")["detail"]
    hr = switch("hr")
    assert entry(hr, "EXIT-P1")["todo"]
    module("TODO")
    ready = act("EXIT-P1", "clear")
    assert entry(ready, "EXIT-P1")["state"] == "DONE" and not entry(ready, "EXIT-P1")["actions"]
    module("ACCESS")
    expect(row("EXIT-P1")).to_contain_text("未执行支付")
    assert not errors, errors
    print("People browser passed: custody, transfer, ticket, repair quarantine, scores, exit freeze, dual revocation, return and handoff.")


if __name__ == "__main__":
    run_in_isolated_browser(verify)
