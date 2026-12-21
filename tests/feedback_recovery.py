"""Check the React error boundary, global errors, reconnect and restricted support in a private local DB."""
import re
from playwright.sync_api import expect
from seal_browser import ROOT, run_in_isolated_browser


def verify(page):
    page.set_default_timeout(7500)
    find = page.locator
    home = ROOT + "api/v1/workspace"
    support = ROOT + "api/v1/actions/collab.report"
    marker = "synthetic-only-exception-detail"
    page.goto(ROOT, wait_until="networkidle")
    expect(find(".hello")).to_be_visible()
    banner = find("main > .oa-feedback.alert")

    def refresh():
        page.evaluate("document.dispatchEvent(new Event('visibilitychange'))")

    for status in (500, 503, 504):
        page.route(home, lambda r: r.fulfill(status=status, body=marker), times=1)
        refresh()
        expect(banner).to_have_attribute("data-level", "error")
        expect(banner).to_contain_text("暂停提交")
        assert marker not in page.content()
        expect(banner.locator(".fb-reference code")).to_have_text(re.compile("^LOCAL-"))
        with page.expect_response(home):
            banner.locator(".fb-retry").click()
        expect(banner).to_have_count(0)
        expect(find(".snack")).to_have_attribute("data-level", "info")
        find(".snack .fb-dismiss").click()

    # Exercise both browser listeners without leaking the rejected value or filename.
    for event in ("error", "unhandledrejection"):
        page.evaluate("""([name, msg]) => {
           const e = name === 'error' ? new ErrorEvent('error',{message:msg,filename:msg})
             : new PromiseRejectionEvent(name,{promise:Promise.resolve(), reason:msg})
           window.dispatchEvent(e)
        }""", [event, marker])
        expect(banner).to_contain_text("页面操作出现异常")
        assert marker not in page.content()
        banner.locator(".fb-dismiss").click()

    # Supply a malformed snapshot to trigger a genuine React render error, without any test endpoint.
    def broken(route):
        data = route.fetch().json()
        data["tasks"] = None
        route.fulfill(json=data)
    page.route(home, broken, times=1)
    refresh()
    fallback = find(".oa-feedback.loading")
    expect(fallback).to_contain_text("页面显示异常")
    expect(find(".workspace")).to_have_count(0)
    page.set_viewport_size({"width": 320, "height": 720})
    assert page.evaluate("document.documentElement.scrollWidth <= window.innerWidth")
    with page.expect_response(support) as reported:
        fallback.locator(".fb-report").click()
    assert reported.value.request.post_data_json["code"] == "RENDER_ERROR"
    expect(fallback.locator(".fb-ticket")).to_be_visible()
    page.set_viewport_size({"width": 1350, "height": 860})
    fallback.locator(".fb-retry").click()
    expect(find(".hello")).to_be_visible()

    # An audit-only seat can report a failure and see its own receipt without access to the duty queue.
    find(".account").click()
    find('dialog [data-seat="aud"]').click()
    expect(find(".seal-audit")).to_be_visible()
    page.route(ROOT + "api/v1/seal/evidence", lambda r: r.abort("failed"), times=1)
    find(".seal-audit form .primary").click()
    with page.expect_response(support) as personal:
        find(".seal-audit .fb-report").click()
    ticket = personal.value.json()["result"]["id"]
    expect(find(".fb-ticket code")).to_have_text(ticket)
    find(".support-mine summary").click()
    expect(find(".support-mine code")).to_have_text(ticket)
    expect(find(".cl-root, .support-monitor")).to_have_count(0)

    # Session expiry during an in-flight report must close the old restricted view.
    find(".seal-audit .fb-dismiss").click()
    page.evaluate("window.dispatchEvent(new ErrorEvent('error'))")
    page.route(support, lambda r: r.fulfill(status=401, json={"message":marker}), times=1)
    find(".fb-report").click()
    expect(fallback).to_contain_text("会话已过期")
    expect(find(".support-mine,.fb-report,.fb-ticket,.seal-audit")).to_have_count(0)
    assert marker not in page.content()
    assert page.evaluate("sessionStorage.getItem('oa-pilot-token')===null")
    print("Feedback recovery passed: global callbacks, 5xx, reconnect, boundary, restricted seat and expiry.")


if __name__ == "__main__":
    run_in_isolated_browser(verify)
