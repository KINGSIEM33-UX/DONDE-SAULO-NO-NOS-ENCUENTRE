import http.client
import sys
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from urllib.parse import urlsplit, urlunsplit

UPSTREAM_HOST = sys.argv[1]
UPSTREAM_PORT = int(sys.argv[2])
LISTEN_PORT = int(sys.argv[3])
CANONICAL_HEADERS = {
    "x-goog-upload-url": "X-Goog-Upload-URL",
    "x-goog-upload-status": "X-Goog-Upload-Status",
    "x-goog-upload-command": "X-Goog-Upload-Command",
    "x-goog-upload-size-received": "X-Goog-Upload-Size-Received",
    "x-goog-upload-header-content-length": "X-Goog-Upload-Header-Content-Length",
    "x-goog-upload-header-content-type": "X-Goog-Upload-Header-Content-Type",
    "x-goog-upload-protocol": "X-Goog-Upload-Protocol",
    "x-goog-upload-chunk-granularity": "X-Goog-Upload-Chunk-Granularity",
    "x-goog-upload-control-url": "X-Goog-Upload-Control-URL",
}
HOP_BY_HOP = {
    "connection", "keep-alive", "proxy-authenticate", "proxy-authorization",
    "te", "trailers", "transfer-encoding", "upgrade", "host",
}

class ProxyHandler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"

    def do_GET(self): self.forward()
    def do_POST(self): self.forward()
    def do_PUT(self): self.forward()
    def do_DELETE(self): self.forward()
    def do_PATCH(self): self.forward()

    def forward(self):
        upstream = http.client.HTTPConnection(UPSTREAM_HOST, UPSTREAM_PORT, timeout=30)
        try:
            length = int(self.headers.get("Content-Length", "0"))
            body = self.rfile.read(length) if length else None
            headers = {
                name: value for name, value in self.headers.items()
                if name.lower() not in HOP_BY_HOP and name.lower() != "content-length"
            }
            upstream.request(self.command, self.path, body=body, headers=headers)
            response = upstream.getresponse()
            payload = response.read()
            self.send_response(response.status)
            for name, value in response.getheaders():
                lower = name.lower()
                if lower in HOP_BY_HOP or lower in {"content-length", "date", "server"}:
                    continue
                if lower == "x-goog-upload-url":
                    parsed = urlsplit(value)
                    value = urlunsplit((
                        "http", f"127.0.0.1:{self.server.server_port}",
                        parsed.path, parsed.query, parsed.fragment
                    ))
                self.send_header(CANONICAL_HEADERS.get(lower, name), value)
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("Connection", "close")
            self.end_headers()
            if payload:
                self.wfile.write(payload)
        except Exception as error:
            payload = (str(error) or "Storage emulator proxy failure").encode()
            self.send_response(502)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Content-Length", str(len(payload)))
            self.send_header("Connection", "close")
            self.end_headers()
            self.wfile.write(payload)
        finally:
            upstream.close()
            self.close_connection = True

    def log_message(self, format, *args):
        pass

server = ThreadingHTTPServer(("127.0.0.1", LISTEN_PORT), ProxyHandler)
print(f"READY={server.server_port}", flush=True)
server.serve_forever()
