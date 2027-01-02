"""Start the offline CueContour ball annotation editor."""
import argparse
import sys
import webbrowser
from pathlib import Path

from annotator import media
from annotator.server import Workbench
from annotator.store import Library


def main():
    parser = argparse.ArgumentParser(description="CueContour · 本机逐球标注")
    parser.add_argument("--library", type=Path, default=Path.home() / "CueContour" / "标注库")
    parser.add_argument("--no-browser", action="store_true", help="只打印本机入口")
    parser.add_argument("--circle", nargs=3, type=float, metavar=("X", "Y", "R"), action="append",
                        help="可重复，指定首张原图转正后的候选圆，第三个值是半径")
    parser.add_argument("files", type=Path, nargs="*")
    options = parser.parse_args()
    if options.circle and len(options.files) != 1:
        parser.error("为单张照片指定候选时请只选一份原图")
    book = Library(options.library)
    try:
        port = 18000 + int(book.library_id[:6], 16) % 25000
        try:
            server = Workbench(book, port, idle=180 if not options.no_browser else 0)
        except OSError as error:
            raise ValueError("工作库已打开或端口被占用，请回到先前窗口") from error
        with server:
            for path in options.files:
                source = media.inspect_file(path)
                book.register(source, [dict(circle=c, origin="手工给定的候选") for c in options.circle or []])
            print("CueContour · 逐球标注    关闭工具前请保留此进程", flush=True)
            print(server.url, flush=True)
            if not options.no_browser:
                webbrowser.open(server.url)
            try:
                server.serve_forever()
            except KeyboardInterrupt:
                pass
    finally:
        book.close()


if __name__ == "__main__":
    try:
        main()
    except (OSError, ValueError) as exc:
        sys.exit(str(exc))
