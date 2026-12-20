"""Exercise draft revision, internal proofing, scoped acknowledgements and supervision."""
import datetime as dt
import hashlib

from playwright.sync_api import expect

if __package__:
    from .seal_browser import DESKTOP, MOBILE, OUTPUT, ROOT, run_in_isolated_browser
else:
    from seal_browser import DESKTOP, MOBILE, OUTPUT, ROOT, run_in_isolated_browser


def verify(page):
    errors = []
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.set_default_timeout(9000)
    page.goto(ROOT, wait_until="networkidle")
    find = page.locator
    expect(find(".hello")).to_be_visible()
    modal = find("dialog[open]")
    panel = find(".gov-root")
    specialist = find('select[name="govDemo"]')
    OUTPUT.mkdir(parents=True, exist_ok=True)

    def switch(seat, same=False):
        with page.expect_response("**/api/v1/workspace") as response:
            if specialist.count():
                specialist.select_option(seat)
            else:
                find(".seat-button" if same else ".account").click()
                modal.locator(f'[data-seat="{seat}"]').click()
        assert response.value.ok
        data = response.value.json()
        assert data["actor"]["assignmentId"] == seat
        if seat in ("finance", "legal"):
            assert not ({"finance", "overtime", "collab", "calendar", "seal", "time"} & data.keys())
            expect(specialist).to_have_value(seat)
        else:
            expect(find(".hello")).to_be_visible()
        return data

    def nav(label):
        find("aside nav button").filter(has_text=label).click()
        expect(find(".page-heading h1")).to_have_text(label)

    def module(code):
        if not specialist.count():
            nav("集团服务")
        tab = panel.locator(f'button[data-module="{code}"]')
        tab.click()
        expect(tab).to_have_attribute("aria-pressed", "true")

    def row(key):
        return panel.locator(f'[data-entry="{key}"]')

    def command(action, control):
        with page.expect_response("**/api/v1/workspace") as refreshed:
            with page.expect_response("**/api/v1/actions/" + action) as response:
                control.click()
            outcome = response.value.json()
            assert response.value.ok and outcome["ok"], (action, outcome.get("code"))
        assert refreshed.value.ok
        expect(modal).to_have_count(0)
        return outcome["result"]["id"], refreshed.value.json()

    def act(key, action, **values):
        code = "records." + action
        row(key).locator(f'[data-action="{code}"]').click()
        expect(modal.locator("input[name]")).to_have_count(len(values))
        for field, value in values.items():
            modal.locator(f'input[name="{field}"]').fill(str(value))
        submit = modal.locator(".primary")
        expect(submit).to_be_enabled()
        return command(code, submit)

    def snapshot(name, size):
        page.set_viewport_size(size)
        page.evaluate("window.scrollTo(0,0)")
        page.evaluate("document.fonts.ready")
        expect(find(".snack")).to_have_count(0)
        expect(find("main .alert")).to_have_count(0)
        page.wait_for_function("document.documentElement.scrollWidth <= innerWidth + 1")
        page.screenshot(path=str(OUTPUT / name), animations="disabled", full_page=False)
        page.set_viewport_size(DESKTOP)

    def entry(data, key):
        return next(e for e in data["governance"]["entries"] if e["id"] == key)

    def hidden(data, key):
        assert all(e["id"] != key for e in data["governance"]["entries"])

    def vote(seat, key, note, return_for_revision=False):
        data = switch(seat)
        assert entry(data, key)["todo"]
        module("CONTRACT")
        _, data = act(key, "rework" if return_for_revision else "approve", note=note)
        assert not entry(data, key)["todo"]
        return data

    owner = switch("a1")
    due = (dt.date.fromisoformat(owner["time"]["businessDate"]) + dt.timedelta(days=15)).isoformat()
    module("CONTRACT")
    first, _ = act("SERVICE-1", "create", party="S001", due=due, amount=450, terms="提交两份调研报告")
    alternate = switch("b1", same=True)
    assert owner["actor"]["personId"] == alternate["actor"]["personId"]
    hidden(alternate, first)
    hidden(switch("legal"), first)
    vote("ma", first, "需求清楚")
    vote("finance", first, "金额核对")
    vote("legal", first, "请补充验收要求", return_for_revision=True)

    switch("a1")
    module("CONTRACT")
    expect(row(first)).to_contain_text("请补充验收要求")
    contract, data = act(first, "revise", party="S001", due=due, amount=500, terms="提交两份报告，逐份签收")
    assert contract != first and entry(data, first)["state"] == "CLOSED"
    assert "v2" in entry(data, contract)["title"]
    vote("finance", contract, "修订金额已核对")
    vote("ma", contract, "同意分批验收")
    vote("legal", contract, "已核验双方义务与验收标准")
    snapshot("records-contract.png", DESKTOP)

    switch("a1")
    module("CONTRACT")
    _, data = act(contract, "link")
    seal = next(r for r in data["seal"]["requests"] if contract in r["body"])
    assert seal["sealId"] == "A-DEPT" and seal["stage"] == "PENDING"
    assert seal["digest"] == hashlib.sha256(seal["body"].encode("utf-8")).hexdigest()
    assert seal["digest"] in entry(data, contract)["detail"]
    expect(row(contract).locator('[data-action="records.confirm"]')).to_have_count(0)
    switch("ma")
    nav("审批中心")
    find(".task-line").filter(has_text=seal["title"]).click()
    expect(modal.locator(".seal-document p")).to_have_text(seal["body"])
    modal.get_by_role("button", name="同意", exact=True).click()
    key, _ = command("seal.decide", modal.locator(".actions .primary"))
    assert key == seal["id"]
    switch("a2")
    nav("印控管理")
    stamp = find("main .seal-root")
    stamp.locator('[data-request="' + seal["id"] + '"]').click()
    stamp.get_by_role("button", name="模拟核销", exact=True).click()
    modal.get_by_role("checkbox").check()
    key, _ = command("seal.execute", modal.get_by_role("button", name="模拟核销", exact=True))
    assert key == seal["id"]

    switch("a1")
    module("CONTRACT")
    _, active = act(contract, "confirm")
    assert entry(active, contract)["state"] == "ACTIVE"
    switch("ma")
    module("CONTRACT")
    act(contract, "inspect", amount=500, voucher="GR01")
    switch("finance")
    module("CONTRACT")
    _, paid = act(contract, "payment", amount=500, voucher="PAY01")
    assert entry(paid, contract)["state"] == "DONE"
    expect(row(contract)).to_contain_text("模拟付款 500 元")

    switch("ma")
    module("DISPATCH")
    notice, _ = act("DRAFT-A", "draft", title="设备清点通知", text="请确认设备及存放位置",
                    level=1, targets="a1,a2", due=due)
    hidden(switch("a1"), notice)
    switch("dir")
    module("DISPATCH")
    _, issued = act(notice, "issue")
    assert "号" in entry(issued, notice)["title"]
    switch("a1")
    module("DISPATCH")
    _, received = act(notice, "receipt")
    assert [a["code"] for a in entry(received, notice)["actions"]] == ["records.report"]
    act(notice, "report", note="样机已移交至一号库")
    hidden(switch("b1", same=True), notice)
    switch("ma")
    module("DISPATCH")
    expect(row(notice)).to_contain_text("样机已移交至一号库")
    expect(row(notice).locator('[data-action="records.accept"]')).to_have_count(0)
    act(notice, "remind")
    peer = switch("a2")
    assert "一号库" not in entry(peer, notice)["detail"]
    module("DISPATCH")
    expect(row(notice)).to_contain_text("催办 1 次")
    snapshot("records-dispatch-mobile.png", MOBILE)
    act(notice, "receipt")
    act(notice, "report", note="其余设备已清点")
    switch("ma")
    module("DISPATCH")
    expect(row(notice)).to_contain_text("办结 2/2")
    _, archived = act(notice, "accept")
    assert entry(archived, notice)["state"] == "DONE"
    assert not errors, errors
    print("Record workflows passed: revision, review, internal seal, postings, issue, isolation and completion.")


if __name__ == "__main__":
    run_in_isolated_browser(verify)

