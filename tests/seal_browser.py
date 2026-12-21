"""Browser verification of the local seal workflow. Run after installDist like browser_smoke.py."""
import json
import os
import socket
import subprocess
import time

from playwright.sync_api import expect, sync_playwright

if __package__:
    from .browser_smoke import PORT, REPO, ROOT
else:
    from browser_smoke import PORT, REPO, ROOT


# Routine checks must not overwrite the reviewed images embedded in the README.
OUTPUT = REPO / ("output/preview" if os.environ.get("OA_UPDATE_PREVIEWS") == "1" else "tmp/test-preview")
DESKTOP = {"width": 1440, "height": 920}
MOBILE = {"width": 390, "height": 960}


def verify(page):
    errors = []
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.set_default_timeout(8000)
    page.goto(ROOT, wait_until="networkidle")
    find = page.locator
    expect(find(".hello")).to_be_visible()
    modal = find("dialog[open]")
    panel = find("main .seal-root").first

    def button(area, label):
        return area.get_by_role("button", name=label, exact=True)

    def nav(label):
        find("aside nav button").filter(has_text=label).click()
        expect(find(".page-heading h1")).to_have_text(label)

    def seals():
        nav("印控管理")
        expect(panel).to_be_visible()

    def tab(label):
        panel.locator(".seal-tabs button").filter(has_text=label).click()

    def switch(seat, same=False):
        find(".seat-button" if same else ".account").click()
        with page.expect_response("**/api/v1/workspace") as refreshed:
            modal.locator(f'[data-seat="{seat}"]').click()
        assert refreshed.value.ok
        data = refreshed.value.json()
        assert data["actor"]["assignmentId"] == seat
        expect(find(".hello")).to_be_visible()
        return data

    def command(control, action):
        # Observe the POST and the workspace refresh performed by the app. Never log bearer tokens.
        with page.expect_response("**/api/v1/workspace") as refreshed:
            with page.expect_response("**/api/v1/actions/seal." + action) as response:
                control.click()
            result = response.value.json()
            assert response.value.ok and result["ok"], (action, result.get("code"))
        assert refreshed.value.ok
        expect(modal).to_have_count(0)
        return result["result"]["id"], refreshed.value.json()

    def item(rows, key):
        return next(row for row in rows if row["id"] == key)

    def request(data, key):
        return item(data["seal"]["requests"], key)

    def capture(name, dimensions):
        page.set_viewport_size(dimensions)
        page.evaluate("window.scrollTo(0, 0)")
        page.evaluate("document.fonts.ready")
        expect(find(".snack")).to_have_count(0)
        expect(find("main .alert")).to_have_count(0)
        expect(modal).to_have_count(0)
        page.wait_for_function("document.documentElement.scrollWidth <= innerWidth + 1")
        page.screenshot(path=str(OUTPUT / name), animations="disabled", full_page=False)

    def apply(title, original, mode):
        seals()
        if panel.locator("form").count() == 0:
            button(panel, "申请用印").first.click()
        form = panel.locator("form")
        form.locator("select").first.select_option("A-DEPT")
        form.locator(".seal-pair select").first.select_option(mode)
        if mode == "LOAN":
            form.locator(".seal-pair select").last.select_option("2")
            due = form.locator('input[type="datetime-local"]')
            assert due.input_value() and due.evaluate("(field) => field.checkValidity()")
        form.locator('input[maxlength="80"]').fill(title)
        form.locator("textarea").fill(original)
        button(form, "核对原文").click()
        expect(form.locator(".seal-document p")).to_have_text(original)
        expect(form.locator(".seal-watermark")).to_contain_text("林知远")
        key, data = command(button(form, "确认提交"), "apply")
        record = request(data, key)
        assert record["body"] == original and record["mode"] == mode
        assert record["stage"] == "PENDING" and record["route"] == "MANAGER"
        assert record["count"] == (2 if mode == "LOAN" else 1)
        assert item(data["tasks"], key)["kind"] == "SEAL"
        return key

    def approve(seat, key, title, original):
        data = switch(seat)
        assert item(data["tasks"], key)["canDecide"]
        nav("审批中心")
        find(".task-line").filter(has_text=title).click()
        expect(modal).to_contain_text(original)
        button(modal, "同意").click()
        result, data = command(modal.locator(".actions .primary"), "decide")
        assert result == key
        assert not item(data["tasks"], key)["canDecide"]
        return request(data, key)

    def keeper(key):
        data = switch("a2")
        record = request(data, key)
        assert record["canExecute"] and record["stage"] == "READY"
        assert record["expiresAt"]
        seals()
        panel.locator(f'[data-request="{key}"]').click()
        expect(panel.locator(".seal-document p")).to_have_text(record["body"])
        expect(panel.locator(".seal-watermark")).to_contain_text("许宁")

    def confirm_operation(label, action):
        submit = button(modal, label)
        expect(submit).to_be_disabled()
        modal.get_by_role("checkbox").check()
        return command(submit, action)

    def change_review(change_id, expected):
        state = switch("dir")["seal"]["registry"]
        proposal = item(state["changes"], change_id)
        assert proposal["canDecide"] and proposal["status"] == "PENDING"
        seals()
        tab("变更审批")
        row = panel.locator(f'[data-change="{change_id}"]')
        button(row, "同意").click()
        expect(modal).to_contain_text(proposal["sealName"])
        result, data = command(button(modal, "同意变更"), "review")
        assert result == change_id
        registry = data["seal"]["registry"]
        assert item(registry["changes"], change_id)["status"] == "APPROVED"
        seal = item(registry["seals"], proposal["sealId"])
        assert seal["state"] == expected and seal["keeperId"] == "a2"
        return seal

    OUTPUT.mkdir(exist_ok=True, parents=True)
    # The seeded manager has a populated register and no made-up seal tasks.
    seals()
    tab("印章台账")
    expect(panel.locator('[data-seal="A-DEPT"]')).to_contain_text("许宁")
    expect(panel.locator('[data-seal="A-OFFICIAL"]')).to_be_visible()
    capture("seal-desktop.png", DESKTOP)

    a = switch("a1")
    title = "设计样机移交确认"
    original = "产品设计部已完成样机复核。\n同意按交接清单移交两套展示样机。"
    electronic = apply(title, original, "ELECTRONIC")
    b = switch("b1", same=True)
    assert a["actor"]["personId"] == b["actor"]["personId"]
    assert all(row["id"] != electronic for row in b["seal"]["requests"] + b["tasks"])
    assert all(row["deptId"] == "B" for row in b["seal"]["registry"]["seals"])
    seals()
    tab("用印记录")
    expect(panel).not_to_contain_text(title)
    expect(panel).not_to_contain_text(original)
    assert approve("ma", electronic, title, original)["stage"] == "READY"
    keeper(electronic)
    capture("seal-mobile.png", MOBILE)
    page.set_viewport_size(DESKTOP)
    button(panel, "模拟核销").click()
    _, data = confirm_operation("模拟核销", "execute")
    archived = request(data, electronic)
    assert archived["stage"] == "ARCHIVED" and not archived["canExecute"]
    expect(panel.locator(f'[data-request="{electronic}"]')).to_contain_text("已归档")

    # A loan requires two independent reviews. No physical handoff is allowed on pre-check mismatch.
    switch("a1")
    loan_title = "展示活动现场用印"
    source = "本次外借限展厅交接文件使用，共两份。"
    loan = apply(loan_title, source, "LOAN")
    reviewed = approve("ma", loan, loan_title, source)
    assert reviewed["stage"] == "PENDING" and reviewed["route"] == "DIRECTOR"
    assert approve("dir", loan, loan_title, source)["stage"] == "READY"
    keeper(loan)
    button(panel, "核验借出").click()
    modal.locator("textarea").fill("与审批原文不符")
    expect(modal.get_by_role("alert")).to_contain_text("禁止执行")
    modal.get_by_role("checkbox").check()
    expect(button(modal, "核验借出")).to_be_disabled()
    button(modal, "模拟采集相同文本").click()
    expect(modal.locator("textarea")).to_have_value(source)
    _, data = confirm_operation("核验借出", "execute")
    checked_out = request(data, loan)
    assert checked_out["stage"] == "LOANED" and checked_out["canReturn"]
    assert not checked_out["canExecute"]
    button(panel, "登记归还").click()
    modal.locator("textarea").fill("实际交接材料有变更。")
    modal.locator('input[type="number"]').fill("3")
    _, data = confirm_operation("确认登记差异", "return")
    flagged = request(data, loan)
    assert flagged["stage"] == "FLAGGED" and not flagged["canReturn"]
    expect(panel.locator(f'[data-request="{loan}"]')).to_contain_text("核对异常")
    expect(panel).to_contain_text("未生成成功证明")
    expect(panel.locator(".seal-diff mark").last).to_contain_text("实际交接材料有变更")
    assert item(data["seal"]["registry"]["seals"], "A-DEPT")["state"] == "SUSPENDED"

    # Registration and activation require separate proposals and approvals.
    switch("ma")
    seals()
    button(panel, "登记新章").click()
    modal.locator('input[maxlength="80"]').fill("产品设计部资料专用章")
    modal.locator("select").first.select_option("DEPARTMENT")
    modal.locator("select").last.select_option("a2")
    proposal, _ = confirm_operation("确认提交", "change")
    registered = change_review(proposal, "REGISTERED")
    assert registered["version"] == 1
    switch("ma")
    seals()
    tab("印章台账")
    row = panel.locator('[data-seal="' + registered["id"] + '"]')
    button(row, "启用").click()
    activation, _ = confirm_operation("确认提交", "change")
    activated = change_review(activation, "ACTIVE")
    assert activated["id"] == registered["id"] and activated["version"] == 2
    # A separate auditor receives a restricted workspace and no document text.
    find(".account").click()
    with page.expect_response("**/api/v1/workspace") as refresh:
        modal.locator('[data-seat="aud"]').click()
    audit=refresh.value.json()
    assert set(audit)=={"actor","auditSeals","demoActors","serverTime"}
    expect(find(".seal-audit")).to_be_visible()
    find(".sa-fields select").select_option("A-DEPT")
    find(".sa-fields input").first.fill("SH01355")
    with page.expect_download() as download:
        button(find(".seal-audit"),"核验并导出 JSON").click()
    evidence=json.loads(download.value.path().read_text(encoding="utf8"))
    assert evidence["events"] and all(row["empNo"]=="SH01355" for row in evidence["events"])
    assert {row["eventCode"] for row in evidence["events"]}=={"EXECUTE","RETURN"}
    assert original not in str(evidence) and source not in str(evidence)
    assert "实际交接材料" not in str(evidence)
    expect(find(".sa-checked")).to_contain_text("链校验通过")
    page.screenshot(path=str(OUTPUT / "seal-audit.png"))
    find(".seal-audit > label select").select_option("ma")
    expect(find(".hello")).to_be_visible()
    assert not errors, errors
    print("Seal browser: seat isolation, approval, simulated use, loan, discrepancy, registration, activation and filtered audit download passed.")


def run_in_isolated_browser(test):
    with subprocess.Popen([
        "java", "-cp", "server/build/install/oas-pilot/lib/*", "com.group.oa.OaApplication",
        f"--server.port={PORT}", "--logging.level.root=WARN",
        "--spring.datasource.url=jdbc:h2:mem:seal_browser;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000",
    ], cwd=REPO, creationflags=subprocess.CREATE_NO_WINDOW if os.name == "nt" else 0) as process:
        try:
            for _ in range(180):
                if process.poll() is not None:
                    raise RuntimeError("Pilot did not start")
                try:
                    with socket.create_connection(("127.0.0.1", PORT), timeout=0.25):
                        break
                except OSError:
                    time.sleep(0.25)
            else:
                raise TimeoutError("Pilot did not accept local connections")
            with sync_playwright() as pw:
                browser = pw.chromium.launch(headless=True)
                try:
                    test(browser.new_page(viewport=DESKTOP, locale="zh-CN", timezone_id="Asia/Shanghai"))
                finally:
                    browser.close()
        finally:
            if process.poll() is None:
                process.terminate()


if __name__ == "__main__":
    run_in_isolated_browser(verify)
