"""Optional real browser smoke checks. Only disposable, synthetic libraries are used."""
import argparse
import tempfile
import threading
from pathlib import Path

from PIL import Image, ImageDraw
from playwright.sync_api import expect, sync_playwright

from annotator import media
from annotator.server import Workbench
from annotator.catalog import Catalog
from capture_format import sha


def sample(folder):
    path = folder / "球台.png"
    photo = Image.new("RGB", (1920, 1080), "#187456")
    draw = ImageDraw.Draw(photo)
    draw.ellipse([938, 515, 985, 562], fill="#eeeeff")
    draw.ellipse([942, 519, 981, 558], fill="#3666cc")
    draw.ellipse([953, 530, 970, 547], fill="white")
    draw.text((955, 532), "10", fill="black")
    photo.save(path)
    return path


def check(page, x, y, diameter):
    for k, v in zip(("cx", "cy", "diameter"), (x, y, diameter)):
        expect(page.locator("#"+k)).to_have_value(str(v))


def open_editor(context, server, errors):
    page = context.new_page()
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto(server.url)
    page.wait_for_selector("#props")
    return page


def single(context, server, errors):
    page = open_editor(context, server, errors)
    page.click("#manual")
    page.wait_for_selector("#undo:enabled")
    page.select_option("#zoom", "8")
    box = page.locator("#view").bounding_box()
    x, y = box["x"]+box["width"]/2, box["y"]+box["height"]/2
    mouse, key = page.mouse, page.keyboard
    mouse.move(x-80, y+15)
    mouse.down()
    mouse.move(x-64, y+7, steps=4)
    mouse.up()
    check(page, 962, 539, 52)
    mouse.move(x+40, y+20)
    mouse.wheel(0, 100)
    check(page, 962, 539, 51)
    key.press("Control+z")
    check(page, 962, 539, 52)
    key.press("Control+z")
    check(page, 960, 540, 52)
    key.press("Control+y")
    check(page, 962, 539, 52)
    key.press("Control+y")
    check(page, 962, 539, 51)
    for dx in (-125, 95, 66):
        mouse.move(x+dx, y)
        mouse.wheel(0, 100)
    check(page, 962, 539, 48)
    mouse.down()
    mouse.move(x+10, y)
    key.press("Escape")
    mouse.up()
    check(page, 962, 539, 48)
    key.down("Shift")
    mouse.wheel(0, -100)
    key.up("Shift")
    check(page, 962, 539, 48.25)
    second = open_editor(context, server, errors)
    expect(second.locator("#status")).to_contain_text("只读")
    expect(second.locator("#cx")).to_be_disabled()
    second.close()
    page.bring_to_front()
    page.reload()
    check(page, 962, 539, 48.25)
    key.press("Control+z")
    check(page, 962, 539, 48)
    key.press("ArrowRight")
    check(page, 963, 539, 48)
    expect(page.locator("#redo")).to_be_disabled()
    expect(page.locator("#status")).to_contain_text("已自动保存")
    # A dropped request leaves the command in the durable journal. Closing the page
    # without a final successful request must still recover on the next launch.
    page.route("**/api/save", lambda route: route.abort())
    mouse.move(x, y)
    mouse.wheel(0, 100)
    expect(page.locator("#status")).to_contain_text("保存失败")
    assert server.book.snapshot()["items"][0]["circle"] == [963, 539, 24]
    page.close()
    page = open_editor(context, server, errors)
    check(page, 963, 539, 47)
    expect(page.locator("#status")).to_contain_text("已自动保存")
    item = server.book.snapshot()["items"][0]
    assert item["circle"] == [963, 539, 23.5] and item["proposal"]["circle"] == [960, 540, 26]
    page.keyboard.press("Control+z")
    check(page, 963, 539, 48)
    page.close()


def smoke(browser, scale, folder):
    src = sample(folder)
    before = sha(src)
    book = Catalog(folder / "work")
    errors = []
    try:
        book.register(media.inspect_file(src), [dict(origin="原始候选", circle=[960, 540, 26])])
        with Workbench(book) as server:
            thread = threading.Thread(target=server.serve_forever, daemon=True)
            thread.start()
            try:
                with browser.new_context(viewport={"width": 1440, "height": 900},
                                         device_scale_factor=scale) as context:
                    context.set_default_timeout(8500)
                    single(context, server, errors)
            finally:
                server.shutdown()
                thread.join()
        assert not errors, errors
        assert sha(src) == before
    finally:
        book.close()


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--channel", choices=("chrome", "msedge", "chromium"), default="chrome")
    parser.add_argument("--scale", type=float, default=1.0)
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as temp, sync_playwright() as pw:
        with pw.chromium.launch(channel=args.channel, headless=True) as browser:
            smoke(browser, args.scale, Path(temp))
    print(f"OK {args.channel} DPR {args.scale:g}")


if __name__ == "__main__":
    main()
