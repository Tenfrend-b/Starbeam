"""Local Maven mirror proxy for NeoForge installer/build downloads (BMCLAPI first).

Usage: python mirror_proxy.py <port> <logfile>
Adapted from benchmark-suite/downloads/_tools/mirror_proxy.py (local copy; logs stay in
platforms/neoforge/.cache). Serves the installer's --mirror paths from fast upstreams.
"""
import http.server
import os
import socketserver
import sys
import time
import urllib.request

HERE = os.path.dirname(os.path.abspath(__file__))
PORT = int(sys.argv[1]) if len(sys.argv) > 1 else 8790
LOG = sys.argv[2] if len(sys.argv) > 2 else os.path.join(HERE, "mirror-proxy.log")
UA = "curl/8.0"
BMCL = "https://bmclapi2.bangbang93.com/maven"
UP = [
    ("bmclapi", BMCL),
    ("central", "https://repo1.maven.org/maven2"),
    ("mojanglibs", "https://libraries.minecraft.net"),
    ("neoforged", "https://maven.neoforged.net/releases"),
]


def log(msg):
    with open(LOG, "a", encoding="utf-8") as f:
        f.write(time.strftime("%H:%M:%S ") + msg + "\n")


def candidates(path):
    if path.startswith("/v1/objects/"):
        return [("piston-data", "https://piston-data.mojang.com")]
    if path.startswith("/v1/products/") or path.startswith("/v1/packages/") or path.startswith("/version/"):
        return [("piston-meta", "https://piston-meta.mojang.com")]
    # BMCLAPI has its own version manifest endpoints under /mc/game/...
    return [(n, b) for n, b in UP]


class Handler(http.server.BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def log_message(self, fmt, *args):
        pass

    def do_HEAD(self):
        self.do_GET(head_only=True)

    def do_GET(self, head_only=False):
        path = self.path.split("?", 1)[0]
        rng = self.headers.get("Range")
        last = None
        for name, base in candidates(path):
            url = base + path
            try:
                headers = {"User-Agent": UA, "Accept": "*/*"}
                if rng:
                    headers["Range"] = rng
                req = urllib.request.Request(url, headers=headers)
                r = urllib.request.urlopen(req, timeout=45)
                data = None
                cl = r.headers.get("Content-Length")
                ct = r.headers.get("Content-Type", "application/octet-stream")
                self.send_response(r.status)
                self.send_header("Content-Type", ct)
                if cl is not None:
                    self.send_header("Content-Length", cl)
                if r.headers.get("Content-Range"):
                    self.send_header("Content-Range", r.headers["Content-Range"])
                self.send_header("Accept-Ranges", "bytes")
                self.send_header("Connection", "close")
                self.end_headers()
                if head_only:
                    r.close()
                    log("HEAD 200 %s <- %s (%s)" % (path, name, cl))
                    return
                total = 0
                while True:
                    chunk = r.read(262144)
                    if not chunk:
                        break
                    self.wfile.write(chunk)
                    total += len(chunk)
                r.close()
                self.close_connection = True
                log("GET 200 %s <- %s (%s bytes)" % (path, name, total))
                return
            except Exception as e:  # noqa
                last = "%s: %r" % (name, e)
                continue
        log("GET FAIL %s (%s)" % (path, last))
        try:
            self.send_response(404)
            self.send_header("Content-Length", "0")
            self.send_header("Connection", "close")
            self.end_headers()
            self.close_connection = True
        except Exception:
            pass


class Server(socketserver.ThreadingMixIn, http.server.HTTPServer):
    daemon_threads = True
    allow_reuse_address = True


if __name__ == "__main__":
    os.makedirs(os.path.dirname(LOG), exist_ok=True)
    with open(LOG, "a", encoding="utf-8") as f:
        f.write("=== proxy start on %d ===\n" % PORT)
    Server(("127.0.0.1", PORT), Handler).serve_forever()
