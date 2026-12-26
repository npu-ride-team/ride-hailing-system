"""JSON client shared by the local demo and the standalone smoke-test container."""

import json
from urllib.error import HTTPError
from urllib.request import ProxyHandler, Request, build_opener

_opener = build_opener(ProxyHandler({}))


def request(base, path, token=None, body=None, method=None, *, traceparent=None):
    headers = {"Content-Type": "application/json"}
    if token:
        headers["Authorization"] = "Bearer " + token
    if traceparent:
        headers["traceparent"] = traceparent
    req = Request(
        base + path,
        headers=headers,
        method=method,
        data=None if body is None else json.dumps(body).encode(),
    )
    try:
        with _opener.open(req, timeout=15) as reply:
            raw = reply.read()
            return json.loads(raw) if raw else None
    except HTTPError as err:
        message = err.read(400).decode(errors="replace")
        raise ValueError(f"{req.get_method()} {path}: {err.code} {message}") from err
