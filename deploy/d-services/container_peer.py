"""Contract fixture for the private container smoke-test network."""
import os
from http.server import ThreadingHTTPServer

from demo_peer import DemoState, Fixture

if __name__ == "__main__":
    state = DemoState()
    state.secret = os.environ["D_INTERNAL_TOKEN"]
    state.identities = {os.environ["D_ADMIN_BEARER"]: {"id": 3, "role": "ADMIN"},
                        os.environ["D_PASSENGER_BEARER"]: {"id": 1, "role": "PASSENGER"}}
    server = ThreadingHTTPServer(("0.0.0.0",8099), Fixture)
    server.state = state
    server.serve_forever()
