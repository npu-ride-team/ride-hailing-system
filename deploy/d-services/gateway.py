"""Local demo gateway: public D APIs and the prebuilt Vue application only."""

import http.client
import json
import mimetypes
import re
from pathlib import Path
from urllib.parse import unquote, urlsplit
from demo_peer import JsonHandler


class Gateway(JsonHandler):
    def dispatch(self):
        path = urlsplit(self.path).path
        if path == "/api/session":
            token = self.headers.get("Authorization", "").removeprefix("Bearer ")
            actor = self.server.state.identities.get(token)
            return self.send_json(200 if actor else 401, actor or {})
        match = re.fullmatch(r"/(pricing|payment)(/api/(?:pricing|finance)(?:/[A-Za-z0-9._-]+)*)", path)
        if match and ".." not in path:
            service, endpoint = match.groups()
            length = int(self.headers.get("Content-Length", 0))
            if not 0 <= length <= 65536:
                return self.send_json(413, {})
            forwarded = (
                "Authorization",
                "Content-Type",
                "X-Request-Id",
                "traceparent",
                "X-Callback-Timestamp",
                "X-Callback-Id",
                "X-Callback-Signature",
            )
            headers = {key: self.headers[key] for key in forwarded if key in self.headers}
            conn = http.client.HTTPConnection("127.0.0.1", self.server.ports[service], timeout=10)
            try:
                query = urlsplit(self.path).query
                conn.request(
                    self.command,
                    endpoint + ("?" + query if query else ""),
                    self.rfile.read(length),
                    headers,
                )
                response = conn.getresponse()
                data = response.read()
                if (
                    response.status == 200
                    and endpoint == "/api/pricing/quotes"
                    and self.command == "POST"
                    and self.server.create_orders
                ):
                    quote = json.loads(data)
                    order_id = self.server.state.add_order(quote["id"])
                    print("演示订单", order_id, flush=True)
                self.send_response(response.status)
                self.send_header("Content-Type", response.getheader("Content-Type", "application/json"))
                if response.getheader("X-Request-Id"):
                    self.send_header("X-Request-Id", response.getheader("X-Request-Id"))
                self.send_header("Content-Length", str(len(data)))
                self.send_header("Cache-Control", "no-store")
                self.end_headers()
                self.wfile.write(data)
            except (TimeoutError, ConnectionError, http.client.HTTPException):
                self.send_json(503, {"message": "D 服务暂不可用"})
            finally:
                conn.close()
            return
        if self.command != "GET":
            return self.send_json(404, {})
        root = self.server.web.resolve()
        file = (root / unquote(path).lstrip("/")).resolve()
        if not file.is_relative_to(root):
            return self.send_json(404, {})
        if file == root:
            file = root / "index.html"
        if not file.is_file():
            return self.send_json(404, {})
        data = file.read_bytes()
        self.send_response(200)
        self.send_header("Content-Type", mimetypes.guess_type(str(file))[0] or "application/octet-stream")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    do_GET = do_POST = do_PUT = do_DELETE = dispatch
