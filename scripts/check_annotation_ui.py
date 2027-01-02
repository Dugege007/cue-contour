"""Optional real browser smoke checks. Only disposable, synthetic libraries are used."""
import argparse
import tempfile
import threading
import time
from pathlib import Path

from PIL import Image, ImageDraw
from playwright.sync_api import expect, sync_playwright

from annotator import media
from annotator.server import Workbench
from annotator.review import Review
from annotator.store import uid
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
    expect(page.locator("#status")).to_contain_text("已自动保存")

    # Close with the text cursor still in the valid diameter box.
    page.locator("#diameter").fill("49.25")
    page.close()
    page = open_editor(context, server, errors)
    check(page, 963, 539, 49.25)
    expect(page.locator("#cx")).to_be_enabled()
    page.keyboard.press("Control+z")
    check(page, 963, 539, 48)
    expect(page.locator("#status")).to_contain_text("已自动保存")
    page.close()


def conflict(context, server, errors):
    page = open_editor(context, server, errors)
    page.route("**/api/save", lambda route: route.abort())
    page.click("#view")
    page.keyboard.press("ArrowRight")
    expect(page.locator("#status")).to_contain_text("保存失败")
    page.close()
    # A different client has edited this same circle before the journal can replay.
    book = server.book
    obj = book.snapshot()["items"][0]
    book.transact(dict(op=uid(), item=obj["id"], type="edit", library=book.library_id,
                       epoch=book.epoch(), circle=[967, 540, 26]))
    page = open_editor(context, server, errors)
    expect(page.locator("#conflict")).to_be_visible()
    assert book.summary(obj["id"])["circle"] == [967, 540, 26]
    page.click("#conflict")
    page.get_by_text("保留副本并重读", exact=True).click()
    check(page, 967, 540, 52)
    expect(page.locator("#cx")).to_be_enabled()
    page.click("#help")
    page.get_by_text("查看冲突副本", exact=True).click()
    expect(page.locator("#content")).to_contain_text("964, 539")
    page.get_by_text("采用副本圆", exact=True).click()
    expect(page.locator("#modal")).to_be_hidden()
    check(page, 964, 539, 48)
    page.keyboard.press("Control+z")
    check(page, 967, 540, 52)
    page.close()


def raw_flow(context, server, errors, folder):
    raw = folder / "empty.png"
    Image.new("RGB", (480, 270), "#22523a").save(raw)
    before = sha(raw)
    source = media.inspect_file(raw)
    book = server.book
    book.register(source)
    fid = source["id"]+".0"
    with book.write():
        book.remember({"frame": fid, "mode": "full"})
    page = context.new_page()
    page.on("pageerror", lambda error: errors.append(str(error)))
    page.goto(server.url)
    page.wait_for_selector("#tip")
    page.click("#excludeFrame")
    page.locator("#choices .primary").click()
    expect(page.locator("#excludeFrame")).to_have_text("恢复原图")
    expect(page.locator("#add")).to_be_disabled()
    expect(page.locator("#excludedFrames")).to_contain_text("1")
    page.reload()
    page.click("#excludedFrames")
    page.locator("#content .batch button").click()
    expect(page.locator("#emptyRight")).to_contain_text("原图已移除")
    page.click("#excludeFrame")
    page.locator("#choices .primary").click()
    expect(page.locator("#add")).to_be_enabled()
    expect(page.locator("#excludedFrames")).to_be_hidden()
    page.keyboard.press("Control+z")
    expect(page.locator("#add")).to_be_disabled()
    page.keyboard.press("Control+y")
    expect(page.locator("#add")).to_be_enabled()
    assert not book.samples(fid)
    assert sha(raw) == before
    page.close()


def smoke(browser, scale, folder):
    src = sample(folder)
    before = sha(src)
    book = Review(folder / "work")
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
                    conflict(context, server, errors)
                    raw_flow(context, server, errors, folder)
            finally:
                server.shutdown()
                thread.join()
        assert not errors, errors
        assert sha(src) == before
    finally:
        book.close()


def review_flow(context, server, errors):
    page = open_editor(context, server, errors)
    expect(page.locator("#stripTitle")).to_contain_text("1 / 9")
    page.get_by_text("10 号 · 建议", exact=True).click()
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 1 / 8")
    page.locator("#thumbs button").nth(2).click()
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 3 / 8")
    page.click("#move")
    page.locator("#content select").select_option(index=1)
    page.locator("#choices .primary").click()
    expect(page.locator("#title")).to_contain_text("确认改挂")
    page.locator("#choices .primary").click()
    expect(page.locator("#returnBar")).to_be_visible()
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 3 / 7")
    expect(page.locator("#filename")).to_contain_text("3.png")
    page.click("#undoLast")
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 3 / 8")
    expect(page.locator("#filename")).to_contain_text("2.png")
    mouse = page.mouse
    box = page.locator("#view").bounding_box()
    x, y = box["x"]+box["width"]/2, box["y"]+box["height"]/2
    mouse.move(x, y)
    mouse.wheel(0, -100)
    check(page, 160, 100, 51)
    page.click("#next")
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 4 / 8")
    check(page, 160, 100, 50)
    page.select_option("#zoom", "4")
    mouse.move(x-5, y+3)
    mouse.down()
    mouse.move(x-1, y-1)
    mouse.up()
    check(page, 161, 99, 50)
    page.close()
    page = open_editor(context, server, errors)
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 4 / 8")
    check(page, 161, 99, 50)
    assert not any(o["confirmed"] for o in server.book.snapshot()["items"])
    page.click("#prev")
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 3 / 8")
    check(page, 160, 100, 51)
    page.keyboard.press("Control+z")
    check(page, 160, 100, 50)
    page.keyboard.press("Control+y")
    check(page, 160, 100, 51)
    page.click("#view")
    page.keyboard.press("Enter")
    expect(page.locator("#returnBar")).to_be_visible()
    page.keyboard.press("Enter")
    check(page, 161, 99, 50)
    assert sum(bool(o["confirmed"]) for o in server.book.snapshot()["items"]) == 1
    page.click("#remove")
    page.locator("#choices .primary").click()
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 4 / 7")
    page.select_option("#filter", "removed")
    expect(page.locator("#remove")).to_have_text("恢复此图")
    page.click("#remove")
    page.locator("#choices .primary").click()
    expect(page.locator("#verdict")).to_have_text("待确认")
    assert not any(o["removed"] for o in server.book.snapshot()["items"])
    page.click("#allCuts")
    expect(page.locator("#stripTitle")).to_contain_text("/ 9")
    page.get_by_text("10 号 · 建议", exact=True).click()
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 1 / 8")
    # Several requests arrive in one event loop turn. Only the last view may win.
    page.locator("#thumbs button").evaluate_all("nodes => [1,4,7].forEach(i => nodes[i].click())")
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 8 / 8")
    expect(page.locator("#filename")).to_contain_text("7.png")
    page.click("#remove")
    page.locator("#choices .primary").click()
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 7 / 7")
    expect(page.locator("#filename")).to_contain_text("6.png")
    page.click("#undoLast")
    expect(page.locator("#stripTitle")).to_have_text("10 号 · 8 / 8")
    expect(page.locator("#filename")).to_contain_text("7.png")
    assert sum(bool(o["confirmed"]) for o in server.book.snapshot()["items"]) == 1
    assert not any(o["removed"] for o in server.book.snapshot()["items"])
    page.close()


def run_queue(browser, folder):
    from test_annotation_review import series

    with tempfile.TemporaryDirectory(dir=folder) as work:
        base = Path(work)
        book = Review(base / "book")
        errors = []
        try:
            series(base, book)
            with Workbench(book) as server:
                thread = threading.Thread(target=server.serve_forever, daemon=True)
                thread.start()
                try:
                    with browser.new_context(viewport={"width": 1280, "height": 720}) as context:
                        context.set_default_timeout(8000)
                        start = time.monotonic()
                        review_flow(context, server, errors)
                        print(f"9 views, 1 confirmed, 0 removed, {time.monotonic()-start:.2f}s")
                finally:
                    server.shutdown()
                    thread.join()
            assert not errors, errors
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
            run_queue(browser, Path(temp))
    print(f"OK {args.channel} DPR {args.scale:g}")


if __name__ == "__main__":
    main()
