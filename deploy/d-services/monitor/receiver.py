"""Local only. Keep alert names and states, never the request body, labels or tokens."""

import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer


class Receiver(BaseHTTPRequestHandler):
    def do_POST(self):
        size = int(self.headers.get("Content-Length", "0"))
        if self.path != "/alerts" or not 0 < size <= 65536:
            return self.send_error(400)
        try:
            message = json.loads(self.rfile.read(size))
            for alert in message["alerts"]:
                print(
                    json.dumps({"alert": alert["labels"]["alertname"], "state": alert["status"]}),
                    flush=True,
                )
        except (KeyError, TypeError, ValueError):
            return self.send_error(400)
        self.send_response(204)
        self.end_headers()


if __name__ == "__main__":
    ThreadingHTTPServer(("", 9080), Receiver).serve_forever()
