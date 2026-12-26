"""Contract fixture for the private container smoke-test network."""

import os
import hmac
import uuid
from http.server import ThreadingHTTPServer

from demo_peer import DemoState, Fixture


class ContainerFixture(Fixture):
    def do_POST(self):
        if self.path != "/fixture/orders":
            return super().do_POST()
        # Only the smoke-test process inside this fixture container creates fake orders.
        if self.client_address[0] != "127.0.0.1" or not hmac.compare_digest(
            self.headers.get("X-Internal-Token", ""), self.server.state.secret
        ):
            return self.send_json(403, {})
        if self.headers.get("Content-Length") != "36":
            return self.send_json(400, {})
        try:
            quote_id = str(uuid.UUID(self.rfile.read(36).decode("ascii")))
        except ValueError:
            return self.send_json(400, {})
        return self.send_json(201, {"id": self.server.state.add_order(quote_id)})


if __name__ == "__main__":
    state = DemoState(os.environ.get("D_CHANNEL_DB", "/tmp/d-channel.sqlite"))
    state.secret = os.environ["D_INTERNAL_TOKEN"]
    state.identities = {
        os.environ["D_ADMIN_BEARER"]: {"id": 3, "role": "ADMIN"},
        os.environ["D_PASSENGER_BEARER"]: {"id": 1, "role": "PASSENGER"},
    }
    server = ThreadingHTTPServer(("0.0.0.0", 8099), ContainerFixture)
    server.state = state
    server.serve_forever()
