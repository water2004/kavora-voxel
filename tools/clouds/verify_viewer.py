"""Opt-in offline browser check. Requires Playwright Chromium, plus Pillow for --pixels.

    python tools/clouds/verify_viewer.py path/to/index.html --pixels

This opens a fresh headless software-rendered profile and reads existing captures.
No images, traces or browser screenshots are written into the study.
"""
import argparse
from io import BytesIO
from pathlib import Path
from urllib.parse import urlsplit
from urllib.request import url2pathname


def open_page(browser, file, errors, scale=1):
    page = browser.new_page(viewport={"width": 1201, "height": 751},
                            device_scale_factor=scale, offline=True)
    page.set_default_timeout(15000)
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.on("request", lambda r: errors.append(r.url) if not r.url.startswith("file:") else None)
    page.goto(file.as_uri())
    page.wait_for_selector("#left img")
    return page


def check_pair(page, index):
    page.wait_for_function("""i => {
        const panes = [['left','openA']]
        if(document.getElementById('stage').dataset.mode!=='single')panes.push(['right','openB'])
        return panes.every(([pane,raw])=>{
            const image=document.querySelector('#'+pane+' img')
            const url=document.getElementById(raw).href
            return image && image.complete && image.naturalWidth===study.output[0] &&
                image.naturalHeight===study.output[1] && image.src===url &&
                (i===null || url.endsWith('-'+String(i).padStart(3,'0')+'.png'))
        })
    }""", arg=index)


def check_ui(page):
    count = 0
    pair = None
    for scene in page.locator("#scene option").evaluate_all("options=>options.map(o=>o.value)"):
        page.select_option("#scene", scene)
        options = page.locator("#a option").evaluate_all("options=>options.map(o=>o.value)")
        frames = 1 + int(page.get_attribute("#track", "max"))
        if len(options) == 1:
            assert page.get_attribute("#stage", "data-mode") == "single"
            assert page.locator("#swap").is_disabled()
        else:
            pair = scene
        for version in options:
            page.select_option("#a", version)
            check_pair(page, 0 if frames > 1 else None)
            count += 1
        if frames > 1:
            page.click("#back")
            check_pair(page, frames-1)
            page.click("#forward")
            check_pair(page, 0)
            page.click("#play")
            page.wait_for_function("document.getElementById('track').value!=='0'")
            page.click("#play")
            check_pair(page, int(page.input_value("#track")))
    if pair is not None:
        page.select_option("#scene", pair)
        page.click("button[data-mode=wipe]")
        check_pair(page, None)
        check_comparison(page)
    page.click("button[data-mode=single]")
    page.wait_for_selector("#left img")
    assert not page.locator("#right img").is_visible()
    if page.locator("#analysis").is_visible():
        page.click("#analysis")
        assert page.locator("#breakdown tr").count() > 0
        page.click("#return")
    page.set_viewport_size({"width": 375, "height": 812})
    assert page.evaluate("document.body.scrollWidth<=375")
    return count


def check_comparison(page):
    page.click("#swap")
    check_pair(page, None)
    divider = page.locator("#divider")
    divider.focus()
    page.keyboard.press("ArrowRight")
    assert divider.get_attribute("aria-valuenow") == "52"
    page.click("button[data-mode=side]")
    left, right = [page.locator("#" + pane + " img").bounding_box() for pane in ("left", "right")]
    assert left["x"] + left["width"] <= right["x"] + 1


def check_pixels(page):
    from PIL import Image

    page.click("button[data-mode=single]")
    page.click("button[data-scale='1']")
    page.wait_for_selector("#left img")
    source = urlsplit(page.locator("#openA").evaluate("node=>node.href"))
    assert source.scheme == "file"
    scale = page.evaluate("devicePixelRatio")
    rect = page.locator("#left img").bounding_box()
    area = page.locator("#stage").bounding_box()
    x, y, w, h = (round(rect[k] * scale) for k in ("x", "y", "width", "height"))
    l, t, a, b = (round(area[k] * scale) for k in ("x", "y", "width", "height"))
    count = 0
    with Image.open(url2pathname(source.path)) as raw, Image.open(BytesIO(page.screenshot())) as screen:
        assert raw.size == (w, h)
        for i in range(max(l, x)+4, min(l+a, x+w)-4, 13):
            for j in range(max(t, y)+4, min(t+b, y+h)-4, 11):
                expected = raw.getpixel((i-x, j-y))[:3]
                actual = screen.getpixel((i, j))[:3]
                assert actual == expected, (scale, i, j, actual, expected)
                count += 1
    assert count
    return count


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("index", type=Path)
    parser.add_argument("--pixels", action="store_true")
    args = parser.parse_args()
    file = args.index.resolve(strict=True)
    from playwright.sync_api import sync_playwright

    errors = []
    with sync_playwright() as p:
        browser = p.chromium.launch(headless=True, args=["--disable-gpu", "--disable-webgl"])
        page = open_page(browser, file, errors)
        print("Scene/version pairs:", check_ui(page))
        page.close()
        if args.pixels:
            for scale in (1, 1.25, 1.5, 1.75, 2, 2.25):
                page = open_page(browser, file, errors, scale)
                print(f"1:1 at {scale:g} DPR, matching RGB samples:", check_pixels(page))
                page.close()
        browser.close()
    if errors:
        raise RuntimeError(errors)


if __name__ == "__main__":
    main()
