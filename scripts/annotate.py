"""Start the offline CueContour ball annotation editor."""
import argparse
import sys
import webbrowser
from pathlib import Path

from annotator import imports, media
from annotator.review import Review
from annotator.server import Workbench, existing_url


def main():
    parser = argparse.ArgumentParser(description="CueContour · 本机逐球标注")
    parser.add_argument("--library", type=Path, default=Path.home() / "CueContour" / "标注库")
    parser.add_argument("--no-browser", action="store_true", help="只打印本机入口")
    parser.add_argument("--circle", nargs=3, type=float, metavar=("X", "Y", "R"), action="append",
                        help="可重复，指定首张原图转正后的候选圆，第三个值是半径")
    parser.add_argument("--mode", choices=("photo", "blind", "cropLocal", "reference"), default="photo")
    parser.add_argument("--seed", action="store_true", help="从有映射的旧人工点或清单建立待审切图")
    parser.add_argument("--prepare-only", action="store_true", help="导入或核对后退出")
    parser.add_argument("files", type=Path, nargs="*")
    options = parser.parse_args()
    if options.circle and len(options.files) != 1:
        parser.error("为单张照片指定候选时请只选一份原图")
    book = Review(options.library)
    try:
        port = 18000 + int(book.library_id[:6], 16) % 25000
        opened = existing_url(book, port)
        if opened:
            if options.files or options.prepare_only:
                raise ValueError("工作库已在运行，请从编辑器导入或先关闭工具")
            if options.no_browser or not webbrowser.open(opened):
                print(opened, flush=True)
            return
        try:
            server = Workbench(book, port, idle=180 if not options.no_browser else 0)
        except OSError as error:
            raise ValueError("工作库已打开或端口被占用，请回到先前窗口") from error
        with server:
            if options.circle:
                if options.mode != "photo":
                    parser.error("手工候选仅用于原图")
                source = media.inspect_file(options.files[0])
                book.register(source, [dict(circle=c, origin="手工给定的候选") for c in options.circle])
            elif options.files:
                entries, issues = imports.prepare(options.files, options.mode)
                for issue in issues:
                    print(issue, file=sys.stderr)
                if entries:
                    stats = book.import_batch(entries, options.seed)
                    print("新增原件 {new} · 候选 {hints} · 待审切图 {cuts}".format(**stats))
                if issues and options.prepare_only:
                    raise ValueError("部分素材未能导入")
            if options.prepare_only:
                return
            print("CueContour · 逐球标注    关闭工具前请保留此进程", flush=True)
            with book.write():
                book.setting("running", server.token)
            try:
                if options.no_browser or not webbrowser.open(server.url):
                    print(server.url, flush=True)
                server.serve_forever()
            except KeyboardInterrupt:
                pass
            finally:
                with book.write():
                    book.setting("running", None)
    finally:
        book.close()


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as exc:
        sys.exit(str(exc))
