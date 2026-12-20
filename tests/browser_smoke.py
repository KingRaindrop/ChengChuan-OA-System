"""Run the installed pilot in an isolated JVM and database. Requires Playwright Chromium."""
import datetime as dt
import os
import random
import socket
import subprocess
import time
from contextlib import nullcontext
from pathlib import Path
from playwright.sync_api import sync_playwright, expect

REPO = Path(__file__).resolve().parents[1]
# Some hosts hand out only low ephemeral ports. Probe a high loopback port explicitly.
for PORT in random.sample(range(20000, 60000), 64):
    with socket.socket() as sock:
        try:
            sock.bind(("127.0.0.1", PORT))
        except OSError:
            continue
        break
else:
    raise RuntimeError("Could not allocate a browser-safe local port")
ROOT = f"http://127.0.0.1:{PORT}/"
def verify(page):
    page.set_default_timeout(5500)
    errors = []
    page.on("pageerror", lambda err: errors.append(str(err)))
    page.goto(ROOT, wait_until="networkidle")
    find = page.locator
    expect(find(".task-line")).to_have_count(4)
    def swap(seat):
        find(".account").click()
        with page.expect_response("**/api/v1/workspace") as result:
            find(f'[data-seat="{seat}"]').click()
        assert result.value.ok
        expect(find(".hello")).to_be_visible()
        return result.value.json()
    def nav(label):
        find("aside nav button").filter(has_text=label).click()
    def command(loc, action, code=200):
        with (page.expect_response("**/api/v1/workspace") if code in [200,409] else nullcontext()), page.expect_response("**/api/v1/actions/" + action) as response:
            loc.click()
        assert response.value.status==code,(action,response.value.status,response.value.text()[:80])
        page.wait_for_load_state("networkidle")
        return response.value.json()
    def choose(q, flag):
        find(".task-line").filter(has_text=q).first.click()
        find("dialog").get_by_role("button",name=flag,exact=True).click()
        command(find("dialog .actions .primary"),"time.decide" if q=="请假申请" else "finance.decide")
        expect(find("dialog")).to_have_count(0)

    # Calendar, search, and a real browser check-in.
    find(".schedule .add").click()
    find('dialog input[name="title"]').fill("试点复核")
    command(find("dialog form .primary"),"calendar.add")
    find(".event-line").filter(has_text="试点复核").click()
    command(find("dialog .danger"),"calendar.delete")
    expect(find(".event-line").filter(has_text="试点复核")).to_have_count(0)
    command(find(".punch"),"time.punch")
    expect(find(".punch")).to_contain_text("下班打卡")
    page.keyboard.press("Control+k")
    find('input[type="search"]').fill("交互测试")
    expect(find("dialog .choices button")).to_have_count(1)
    page.keyboard.press("Escape")
    # Mail to document reference, then isolation under a borrowed assignment.
    nav("内部邮件")
    command(find(".cl-message .cl-row").first,"collab.read")
    command(find(".cl-body .row button").first,"collab.preview")
    expect(find(".cl-reader .cl-mark")).to_contain_text("沈清和")
    expect(find("aside [aria-current=page]")).to_contain_text("部门文档")
    person=swap("a1")
    assert person["actor"]["name"]=="林知远"
    nav("内部邮件")
    find("#cl-compose textarea").fill("不得跨席带出的草稿")
    old=page.evaluate("sessionStorage.getItem('oa-pilot-token')")
    find(".seat-button").click()
    with page.expect_response("**/api/v1/workspace") as result:
        find('[data-seat="b1"]').click()
    changed=result.value.json()
    assert changed["actor"]["empNo"]==person["actor"]["empNo"]
    assert all("产品设计部" not in doc['title'] for doc in changed["collab"]["documents"])
    assert page.request.get(ROOT+"api/v1/workspace", headers={"Authorization":"Bearer "+old}).status==401
    nav("内部邮件")
    expect(find("#cl-compose textarea")).to_have_value("")
    # Same employee, one hold, two different approving managers.
    nav("考勤休假")
    when=(dt.date.fromisoformat(person["time"]["businessDate"])+dt.timedelta(days=6)).isoformat()
    find('.time-form input[type=date]').fill(when)
    r=command(find(".time-form .primary"),"time.apply")
    leave_id=r["result"]["id"]
    manager=swap("ma")
    assert next(q for q in manager['tasks'] if q['id']==leave_id)['canDecide']
    choose("请假申请","同意")
    other=swap("mb")
    assert next(q for q in other['tasks'] if q['id']==leave_id)['progress']=="1/2"
    choose("请假申请","同意")
    after=swap("a1")
    assert after["time"]["usedMinutes"]==person["time"]["usedMinutes"]+480
    assert after["time"]["heldMinutes"]==person["time"]["heldMinutes"]
    assert any(e["date"]==when and e["source"]=="LEAVE" for e in after["calendar"]["items"])
    assert next(q for q in after["tasks"] if q["id"]==leave_id)["own"]
    # File an expense; the same test invoice on the other assignment must be denied.
    def expense():
        nav("费控采购")
        inputs=find(".fin-grid form input")
        for n,value in enumerate(["试点物料","82.36","QA-00052410"]):inputs.nth(n).fill(value)
    expense()
    command(find(".fin-grid form .primary"),"finance.expense")
    swap("b1")
    expense()
    denied=command(find(".fin-grid form .primary"),"finance.expense",409)
    assert denied["code"]=="INVOICE_TAKEN"
    manager=swap("ma")
    assert manager["finance"]["heldCents"]==after["finance"]["heldCents"]+8236
    choose("试点物料","同意")
    charged=swap("a1")
    assert charged["finance"]["usedCents"]==after["finance"]["usedCents"]+8236
    assert charged["finance"]["heldCents"]==after["finance"]["heldCents"]
    # Purchase rejection releases the original hold.
    nav("工作台")
    find(".shortcut-grid .orange").click()
    for n,value in enumerate(["试用设备","101.25","QA-2026"]):
        find(".fin-grid form input").nth(n).fill(value)
    command(find(".fin-grid form .primary"),"finance.purchase")
    held=swap("ma")
    assert held['finance']['heldCents']==charged['finance']['heldCents']+10125
    choose("试用设备","驳回")
    returned=swap("a1")
    assert returned['finance']['heldCents']==charged['finance']['heldCents']
    # Service desk, queue progress, personal acceptance.
    nav("服务台")
    command(find(".cl-grid form .primary"),"collab.ticket")
    swap("mb")
    nav("服务台")
    issue=find(".cl-ticket").filter(has_text="IT · OA")
    command(issue.get_by_text("接单",exact=True),"collab.progress")
    command(issue.get_by_text("标记恢复",exact=True),"collab.progress")
    swap("a1")
    nav("服务台")
    command(find(".cl-ticket").filter(has_text="IT · OA").get_by_text("验收通过",exact=True),"collab.confirm")
    expect(find(".cl-ticket").filter(has_text="IT · OA")).to_contain_text("已确认")
    assert not errors,errors
    print("Browser: calendar, punch, search, document, session revocation, leave, expense, duplicate, PR and service desk passed.")

if __name__=="__main__":
    with subprocess.Popen([
        'java', '-cp', 'server/build/install/oas-pilot/lib/*', 'com.group.oa.OaApplication',
        f'--server.port={PORT}', '--logging.level.root=WARN',
        '--spring.datasource.url=jdbc:h2:mem:browser;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=5000',
    ], cwd=REPO, creationflags=subprocess.CREATE_NO_WINDOW if os.name=='nt' else 0) as process:
        try:
            for _ in range(180):
                if process.poll() is not None: raise RuntimeError('pilot did not start')
                try:
                    with socket.create_connection(('127.0.0.1', PORT),timeout=0.25): break
                except OSError: time.sleep(0.25)
            else: raise TimeoutError('pilot did not accept local connections')
            with sync_playwright() as pw:
                browser=pw.chromium.launch(headless=True)
                verify(browser.new_page(viewport={"width":1440,"height":920}))
                browser.close()
        finally:
            if process.poll() is None: process.terminate()
