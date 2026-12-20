"""Rendered light/dark regression for the local pilot. No external browser context."""
import io
import json
from PIL import Image
from playwright.sync_api import expect
from seal_browser import ROOT, OUTPUT, DESKTOP, run_in_isolated_browser


# Compute contrast of visible, enabled text on composited solid sRGB surfaces.
# Image, filter and gradient backdrops need separate visual inspection.
CONTRAST = """() => {
 const parts=s=>{
   const channels=s.match(/[.\\d]+/g)?.map(Number)
   if(s.startsWith('rgb'))return channels
   if(s.startsWith('color(srgb '))return channels.map((v,i)=>i<3?v*255:v)
 }
 const blend=(a,b)=>a.slice(0,3).map((x,i)=>x*(a[3]??1)+b[i]*(1-(a[3]??1)))
 const luminance=x=>x.map(v=>v/255).map(v=>v<=.04045?v/12.92:((v+.055)/1.055)**2.4).reduce((t,x,i)=>t+x*[.2126,.7152,.0722][i],0)
 let bad=[],count=0
 for(const e of document.querySelectorAll("body *")){
   if(![...e.childNodes].some(n=>n.nodeType===3&&n.textContent.trim())||e.closest('svg,option,script,style,:disabled,[aria-hidden=true]')||!e.getClientRects().length)continue
   let chain=[],ok=true
   for(let p=e;p;p=p.parentElement){let cs=getComputedStyle(p)
     if(cs.visibility!=='visible'||+cs.opacity<1||cs.backgroundImage!=='none'){ok=false;break}
     let c=parts(cs.backgroundColor);if(!c){ok=false;break}
     chain.unshift(c);if((c[3]??1)===1)break
   }
   if(!ok||chain[0]?.[3]===0)continue
   const s=getComputedStyle(e),bg=chain.reduce((b,a)=>blend(a,b),[255,255,255])
   if(!parts(s.color))continue
   const l1=luminance(bg),l2=luminance(blend(parts(s.color),bg))
   let r=(Math.max(l1,l2)+.05)/(Math.min(l1,l2)+.05),f=parseFloat(s.fontSize)
   count++
   if(r+1e-5<(f>=24||(+s.fontWeight>=700&&f>=18.67)?3:4.5))
     bad.push([e.tagName,e.className,e.innerText?.slice(0,24),s.color,bg.map(Math.round).join(','),r.toFixed(2)])
 }
 return {bad,count}
}"""


def check(page):
    failed, errors, responses, requests = {}, [], [], []
    page.set_default_timeout(7500)
    page.on("pageerror",lambda e:errors.append(str(e)))
    page.on("request",lambda r:requests.append(r.url))
    page.on("response",lambda r:responses.append((r.url,r.headers.get("cache-control",""))))
    page.emulate_media(color_scheme="dark",reduced_motion="reduce")
    page.add_init_script("""document.addEventListener('DOMContentLoaded',()=>{window.initTheme=document.documentElement.dataset.theme},{once:true})
    new MutationObserver((_,o)=>{
        if(!document.body)return
        window.bodyTheme=document.documentElement.dataset.theme
        o.disconnect()
    }).observe(document,{childList:true,subtree:true})""")
    page.goto(ROOT,wait_until="networkidle")
    find=page.locator
    html=find("html")
    expect(find(".hello")).to_be_visible()
    assert page.evaluate("window.initTheme")=="dark"
    assert page.evaluate("window.bodyTheme")=="dark"
    expect(html).to_have_attribute('data-theme','dark')
    expect(html).to_have_attribute('data-theme-mode','system')
    assert any("immutable" in v for k,v in responses if "/assets/" in k and ".css" in k)
    assert any("no-cache" in v for k,v in responses if k.endswith("/appearance-init.js"))
    assert any("/api/" in k for k,_ in responses)
    assert all("no-store" in v for k,v in responses if "/api/" in k)
    def switch(mode,want=None):
        button=find(f'[data-theme-choice="{mode}"]:visible').first
        button.click()
        expect(html).to_have_attribute("data-theme",want or mode)
        expect(button).to_have_attribute("aria-pressed","true")
        page.wait_for_timeout(90)
    n=len(requests)
    switch("light")
    page.emulate_media(color_scheme="light")
    page.emulate_media(color_scheme="dark")
    expect(html).to_have_attribute("data-theme","light")
    switch("system","dark")
    page.emulate_media(color_scheme="light")
    expect(html).to_have_attribute("data-theme","light")
    switch("dark")
    assert len(requests)==n, requests[n:]
    page.reload(wait_until="networkidle")
    assert page.evaluate("window.initTheme")=="dark"
    assert page.evaluate("window.bodyTheme")=="dark"
    expect(find(".hello")).to_be_visible()
    expect(html).to_have_attribute("data-theme","dark")
    def capture(name):
        expect(find('.snack')).to_have_count(0)
        page.evaluate('window.scrollTo(0,0)')
        page.screenshot(path=str(OUTPUT/name),animations="disabled")
    capture("theme-dark.png")
    switch("light")
    capture("desktop.png")
    page.set_viewport_size({"width":390,"height":920})
    capture("mobile.png")
    switch("dark")
    capture("theme-mobile.png")
    page.set_viewport_size(DESKTOP)
    def nav(name):
        find("aside nav button").filter(has_text=name).first.click()
    nav("内部邮件")
    draft=find("#cl-compose textarea")
    draft.fill("仅用于测试的本地草稿")
    switch("light")
    expect(draft).to_have_value("仅用于测试的本地草稿")
    switch("dark")
    with page.expect_response("**/api/v1/workspace"):
        find(".cl-message .cl-row").first.click()
    with page.expect_response("**/api/v1/workspace"):
        find(".cl-body .row button").first.click()
    expect(find(".cl-reader .cl-mark")).to_contain_text("沈清和")
    paper=find(".cl-reader .doc-paper, .cl-reader.doc-paper").first
    expect(paper).to_be_visible()
    def facts():
        return paper.evaluate("(e)=>[getComputedStyle(e).backgroundColor,getComputedStyle(e).filter,e.querySelector('p').innerText,getComputedStyle(e.querySelector('p')).color]")
    ref=facts()
    assert ref[:2]==['rgb(255, 255, 255)','none'],ref[:2]
    def paper_pixels():
        img=Image.open(io.BytesIO(paper.screenshot(animations="disabled"))).convert("RGB")
        return img.crop((15,3,img.width-15,img.height-3)).tobytes()
    dark_pixels=paper_pixels()
    trace=find(".cl-reader .doc-trace")
    dark_ink=trace.evaluate("e=>getComputedStyle(e).color")
    capture("theme-paper.png")
    switch("light")
    assert facts()==ref
    assert paper_pixels()==dark_pixels
    assert trace.evaluate("e=>getComputedStyle(e).color")!=dark_ink
    switch("dark")
    count=0
    def inspect(label):
        nonlocal count
        page.wait_for_timeout(130)
        report=page.evaluate(CONTRAST)
        count+=report["count"]
        for row in report["bad"]:
            failed.setdefault((row[1],row[3],row[4]),[label]+row)
    inspect("paper")
    for mode in ["light","dark"]:
        switch(mode)
        for i in range(12):
            find("aside nav button").nth(i).click()
            inspect((mode,i))
    nav("工作台")
    page.set_viewport_size({"width":390,"height":920})
    for mode in ["light","dark"]:
        switch(mode)
        assert page.evaluate("document.documentElement.scrollWidth<=innerWidth+1")
    page.set_viewport_size(DESKTOP)
    # Same user in two windows, distinct users on one browser and two jobs of one user.
    with page.expect_popup() as tab:
        page.evaluate("void window.open('/', '_blank')")
    other=tab.value
    other.wait_for_load_state("networkidle")
    expect(other.locator("html")).to_have_attribute("data-theme-mode","dark")
    other.locator('[data-theme-choice=light]').click()
    expect(html).to_have_attribute("data-theme-mode","light")
    other.close()
    def change_identity(button,seat):
        find(button).click()
        with page.expect_response("**/api/v1/workspace"):
            find('dialog [data-seat="'+seat+'"]').click()
        expect(find(".hello")).to_be_visible()
    change_identity(".account","a1")
    expect(html).to_have_attribute("data-theme-mode","system")
    switch("dark")
    page.evaluate("window.oaAppearance.setLocale('zh-HK')")
    change_identity(".seat-button","b1")
    expect(html).to_have_attribute("data-theme-mode","dark")
    expect(html).to_have_attribute("lang","zh-HK")
    change_identity(".account","ma")
    expect(html).to_have_attribute("data-theme-mode","light")
    expect(html).to_have_attribute("lang","zh-CN")
    for seat,root in [('hr','.ot-hr'),('aud','.seal-audit'),('finance','.gov-root'),('legal','.gov-root')]:
        token=page.request.post(ROOT+"api/v1/demo/session",data={"assignmentId":seat}).json()["token"]
        page.evaluate("s=>sessionStorage.setItem('oa-pilot-token',s)",token)
        page.reload(wait_until='domcontentloaded')
        expect(find(root)).to_be_visible()
        for mode in ['light','dark']:
            switch(mode)
            inspect((seat,mode))
    fresh=page.context.browser.new_page(viewport=DESKTOP,color_scheme="dark")
    fresh.add_init_script("""for (const k of ['localStorage','sessionStorage']) Object.defineProperty(window,k,{get(){throw new DOMException('Denied','SecurityError')}})""")
    fresh.goto(ROOT,wait_until="networkidle")
    expect(fresh.locator(".hello")).to_be_visible()
    expect(fresh.locator("html")).to_have_attribute("data-theme","dark")
    fresh.close()
    print("Text samples",count,"low-contrast groups",len(failed))
    if failed: print(json.dumps(list(failed.values())[:30],ensure_ascii=False))
    assert not errors,errors
    assert not failed,"Review foreground and background pairs"
    print("Themes, early document state, cross-tab and profile preferences, storage fallback, cache policy, no switch traffic, paper pixels and text samples passed.")


if __name__=="__main__":
    run_in_isolated_browser(check)
