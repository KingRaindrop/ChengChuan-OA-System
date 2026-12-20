"""Observe the first painted theme over a throttled loopback connection in Chromium."""
from playwright.sync_api import expect
from seal_browser import ROOT, DESKTOP, run_in_isolated_browser


def verify(start_page):
    browser = start_page.context.browser
    for os_mode, pref, target in [
        ("light", "dark", "dark"), ("dark", "light", "light"), ("dark", "system", "dark")
    ]:
        with browser.new_context(viewport=DESKTOP, color_scheme=os_mode) as ctx:
            page = ctx.new_page()
            cdp = ctx.new_cdp_session(page)
            cdp.send("Network.enable")
            cdp.send("Network.setCacheDisabled", {"cacheDisabled": True})
            cdp.send("Network.emulateNetworkConditions", {
                "offline": False, "latency": 180, "downloadThroughput": 256000, "uploadThroughput": 128000
            })
            page.add_init_script(f"""localStorage.setItem('oas-pilot:v1:appearance:default:theme','{pref}')""")
            page.add_init_script("""
              window.appearanceFrames = []
              const check = () => {
                const root = document.documentElement
                if (root) {
                  const bg = getComputedStyle(root).backgroundColor
                  appearanceFrames.push([performance.now(), root.dataset.theme, bg])
                }
                if (!document.querySelector('.hello')) requestAnimationFrame(check)
              }
              requestAnimationFrame(check)
            """)
            page.goto(ROOT, wait_until="domcontentloaded")
            expect(page.locator(".hello")).to_be_visible(timeout=15000)
            page.wait_for_function("performance.getEntriesByName('first-paint').length > 0")
            page.wait_for_timeout(80)
            first, theme_bg, frames = page.evaluate("""() => [
              performance.getEntriesByName('first-paint')[0].startTime,
              getComputedStyle(document.documentElement).backgroundColor,
              window.appearanceFrames
            ]""")
            # Include the animation callback immediately before first-paint when present.
            before = [f for f in frames if f[0] <= first]
            sampled = before[-1:] + [f for f in frames if f[0] > first]
            assert sampled and theme_bg != "rgba(0, 0, 0, 0)"
            invalid = [(int(t), mode, bg) for t, mode, bg in sampled if mode != target or bg != theme_bg]
            assert not invalid, (os_mode, pref, first, invalid[:6], theme_bg)
            print("System", os_mode, "choice", pref, "first-paint", first, "ms, samples", len(sampled), "background", theme_bg)


if __name__ == "__main__":
    run_in_isolated_browser(verify)
