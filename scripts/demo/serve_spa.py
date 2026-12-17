#!/usr/bin/env python3
from __future__ import annotations

import argparse
import functools
import http.server
import sys
from pathlib import Path


class SpaHandler(http.server.SimpleHTTPRequestHandler):
    def _rewrite_spa_path(self) -> None:
        raw_path = self.path.split("?", 1)[0].split("#", 1)[0]
        target = Path(self.directory) / raw_path.lstrip("/")
        if raw_path != "/" and not target.is_file():
            self.path = "/index.html"

    def do_GET(self) -> None:
        self._rewrite_spa_path()
        super().do_GET()

    def do_HEAD(self) -> None:
        self._rewrite_spa_path()
        super().do_HEAD()

    def log_message(self, format: str, *args: object) -> None:
        return


class ReuseThreadingHTTPServer(http.server.ThreadingHTTPServer):
    allow_reuse_address = True
    daemon_threads = True


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--dir", required=True)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, default=5173)
    args = parser.parse_args()

    dist_dir = str(Path(args.dir).resolve())
    handler = functools.partial(SpaHandler, directory=dist_dir)
    with ReuseThreadingHTTPServer((args.host, args.port), handler) as httpd:
        print(f"[SPA] Serving {dist_dir} on http://{args.host}:{args.port}", flush=True)
        httpd.serve_forever()
    return 0


if __name__ == "__main__":
    sys.exit(main())
