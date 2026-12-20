"""Validate responsive business, seal and audit pages in all supported UI languages."""
from playwright.sync_api import expect

if __package__:
    from .seal_browser import ROOT, DESKTOP, run_in_isolated_browser
else:
    from seal_browser import ROOT, DESKTOP, run_in_isolated_browser


def inspect(page):
    errors=[]
    page.on("pageerror",lambda exc:errors.append(str(exc)))
    page.goto(ROOT,wait_until='networkidle')
    selector = page.locator
    def check(which):
        for width in (320,390,840,1000,1350):
            page.set_viewport_size({"width":width,"height":900})
            page.evaluate("document.fonts.ready")
            measured=page.evaluate("document.documentElement.scrollWidth")
            if measured>width+1:
                print(which,lang,width,measured)
                errors.append([which,lang,width,measured])
        page.set_viewport_size(DESKTOP)
    for lang in ('zh-CN','zh-HK','zh-TW','en-US'):
        page.evaluate("lang=>localStorage.setItem('oas-language',lang)",lang)
        for seat in ('ma','a1','aud','hr','finance','legal'):
            token=page.request.post(ROOT+'api/v1/demo/session',data={'assignmentId':seat}).json()['token']
            page.evaluate("token=>sessionStorage.setItem('oa-pilot-token',token)",token)
            page.reload(wait_until='domcontentloaded')
            if seat in ('hr','finance','legal'):
                if seat=='hr':
                    expect(selector('.ot-hr')).to_be_visible()
                    check('hr')
                    selector('[data-workspace=governance]').click()
                expect(selector('.gov-root')).to_be_visible()
                check(seat+' services')
            elif seat=='aud':
                expect(selector('.seal-audit')).to_be_visible()
                check(seat)
            else:
                expect(selector('.hello')).to_be_visible()
                if seat=='ma':
                    assert selector('aside nav button').count()==12
                    for i in range(12):
                        selector('aside nav button').nth(i).click()
                        check(str(i))
                selector('aside nav button').filter(has=selector('svg.lucide-stamp')).click()
                expect(selector('.seal-root')).to_have_count(1)
                if seat=='a1':
                    check('application')
                for i in range(3):
                    selector('.seal-tabs button').nth(i).click()
                    check(seat+str(i))
    assert not errors,errors
    print('4 locales, 5 viewport widths, 12 pages and specialist workspaces and seal tabs, submission and audit passed')


if __name__ == "__main__":
    run_in_isolated_browser(inspect)
