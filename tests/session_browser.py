"""Local-only UI regressions for incomplete responses, session changes and delayed requests."""
from playwright.sync_api import expect
from seal_browser import ROOT, run_in_isolated_browser


def verify(page):
    page.set_default_timeout(7000)
    errors = []
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.goto(ROOT, wait_until="networkidle")
    find = page.locator
    api = ROOT + "api/v1/"
    home = api + "workspace"
    expect(find(".hello")).to_be_visible()

    def check(ok, reason):
        if not ok:
            errors.append(reason)

    def swap(seat, own=False):
        find(".seat-button" if own else ".account").click()
        with page.expect_response(home) as res:
            find(f'dialog [data-seat="{seat}"]').click()
        assert res.value.json()["actor"]["assignmentId"] == seat
        expect(find(".seal-audit" if seat == "aud" else ".hello")).to_be_visible()

    def expire(route):
        route.fulfill(status=401, json={"code": "SESSION_EXPIRED"})

    def refresh():
        with page.expect_response(home):
            page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")

    # Hold a completed response in this page until we explicitly release it.
    def delay(path):
        page.evaluate("""path => {
            const original = window.fetch
            window.fetch = async (...args) => {
                if (!String(args[0]).endsWith(path)) return original(...args)
                window.fetch = original
                const response = await original(...args)
                await new Promise(resolve => window.releaseResponse = resolve)
                delete window.releaseResponse
                return response
            }
        }""", "/api/v1/" + path)

    def release():
        page.evaluate("window.releaseResponse()")
        page.wait_for_load_state("networkidle")
        page.evaluate("new Promise(r => requestAnimationFrame(() => requestAnimationFrame(r)))")

    # Let the actual database commit, then deliver a truncated success response. A manual
    # retry must carry the original idempotency key and return the existing schedule entry.
    add_url = api + "actions/calendar.add"
    attempts = []

    def incomplete(route):
        original = route.fetch()
        assert original.ok and original.json()["ok"]
        attempts.append(route.request.header_value("idempotency-key"))
        route.fulfill(status=200, content_type="application/json", body='{"ok":')

    page.route(add_url, incomplete, times=1)
    title = "本地回执重试"
    find(".schedule .add").click()
    find('dialog input[name="title"]').fill(title)
    save = find("dialog form .primary")
    save.click()
    expect(find("dialog .modal-error")).to_be_visible()
    with page.expect_response(home) as refreshed, page.expect_response(add_url) as retry:
        save.click()
    attempts.append(retry.value.request.header_value("idempotency-key"))
    check(attempts[0] and attempts[0] == attempts[1], "Retry replaced the command key")
    check(retry.value.json()["replayed"], "Retry created a new event")
    events = refreshed.value.json()["calendar"]["items"]
    check(sum(item["title"] == title for item in events) == 1, "Duplicate calendar event")
    expect(find("dialog")).to_have_count(0)

    # A slow preview must not pull a user back to the document after they have navigated away.
    find("aside nav button").filter(has_text="部门文档").click()
    delay("actions/collab.preview")
    find(".cl-ticket .secondary").first.click()
    page.wait_for_function("!!window.releaseResponse")
    find(".brand").click()
    expect(find(".hello")).to_be_visible()
    with page.expect_response(home):
        page.evaluate("window.releaseResponse()")
    page.wait_for_load_state("networkidle")
    check(find(".hello").is_visible(), "Slow preview changed the active page")

    # The old seat's refresh may finish after its successor has loaded.
    swap("a1")
    delay("workspace")
    refresh()
    page.wait_for_function("!!window.releaseResponse")
    swap("b1", own=True)
    release()
    expect(find(".seat-button")).to_contain_text("数字技术部")

    # Expire the current workspace while a search is open. Re-entering the default demo
    # account should never restore the previous seat's search, navigation or notifications.
    find("aside nav button").filter(has_text="内部邮件").click()
    find(".search-button").click()
    find("dialog input[type=search]").fill("前一岗位的临时搜索")
    page.route(home, expire, times=1)
    refresh()
    expect(find(".loading")).to_contain_text("会话已过期")
    assert page.evaluate("sessionStorage.getItem('oa-pilot-token') === null")
    with page.expect_response(home):
        find(".loading .primary").click()
    expect(find(".account")).to_contain_text("沈清和")
    check(not find("dialog").count() and find(".hello").is_visible(), "Previous seat restored after expiry")
    if find("dialog").count():
        page.keyboard.press("Escape")

    # The finance view distinguishes an absent budget from an absent approver.
    def no_budget(route):
        state = route.fetch().json()
        state["finance"].update(budgetConfigured=False, canSubmit=False)
        route.fulfill(json=state)

    page.route(home, no_budget, times=1)
    refresh()
    find("aside nav button").filter(has_text="费控采购").click()
    expect(find(".fin-note")).to_be_visible()
    check("尚未配置预算" in find(".fin-note").inner_text(), "Missing budget labelled as missing supervisor")

    # If the workspace expires while a successful export is in flight, no download may run.
    downloads = []
    page.on("download", lambda _: downloads.append(True))
    swap("aud")
    delay("seal/evidence")
    with page.expect_response(api + "seal/evidence") as export:
        find(".seal-audit form .primary").click()
    assert export.value.ok
    page.wait_for_function("!!window.releaseResponse")
    page.route(home, expire, times=1)
    refresh()
    expect(find(".loading")).to_contain_text("会话已过期")
    release()
    find(".loading .primary").click()
    expect(find(".hello")).to_be_visible()
    check(not downloads, "Delayed audit export ran after expiry")

    # Export uses its own API and must enforce the same expiry behavior as the main workspace.
    swap("aud")
    page.route(api + "seal/evidence", expire, times=1)
    find(".seal-audit form .primary").click()
    expect(find(".loading, .seal-audit .alert")).to_contain_text("会话已过期")
    check(not find(".seal-audit").count(), "Expired auditor workspace remained visible")
    check(page.evaluate("sessionStorage.getItem('oa-pilot-token') === null"), "Expired auditor session retained")

    # An approval's success must not clear the re-entry prompt on a subsequent 401.
    if find(".seal-audit").count():
        find(".seal-audit > label select").select_option("ma")
    else:
        find(".loading .primary").click()
    expect(find(".hello")).to_be_visible()
    find(".task-line").filter(has_text="请假申请").first.click()
    find("dialog").get_by_role("button", name="同意", exact=True).click()
    page.route(home, expire, times=1)
    with page.expect_response(home), page.expect_response(api + "actions/time.decide") as vote:
        find("dialog .actions .primary").click()
    assert vote.value.ok
    page.wait_for_load_state("networkidle")
    check(find(".loading .primary").is_visible(), "Approval dismissed the re-entry prompt")
    assert not errors, errors
    print("Session browser passed: incomplete receipt, replay, delayed preview and refresh, expiry, budget and audit.")


if __name__ == "__main__":
    run_in_isolated_browser(verify)
