"""Assert the sampled payment actually called pricing, using Jaeger's OTLP query API."""

import json
import time
from urllib.error import HTTPError, URLError
from urllib.request import urlopen


def has_payment_to_pricing(trace):
    spans = {}
    for group in trace.get("resourceSpans", []):
        service = next(
            (
                attr["value"].get("stringValue")
                for attr in group["resource"]["attributes"]
                if attr["key"] == "service.name"
            ),
            None,
        )
        for scope in group.get("scopeSpans", []):
            for span in scope.get("spans", []):
                spans[span["spanId"]] = (service, span)
    for service, span in spans.values():
        if service != "pricing-service" or span.get("kind") not in (2, "SPAN_KIND_SERVER"):
            continue
        parent = spans.get(span.get("parentSpanId"))
        if parent and parent[0] == "payment-service" and parent[1].get("kind") in (3, "SPAN_KIND_CLIENT"):
            return True
    return False


def verify_export(query_url, trace_id, private_values):
    deadline = time.monotonic() + 50
    while time.monotonic() < deadline:
        try:
            with urlopen(f"{query_url}/api/v3/traces/{trace_id}", timeout=4) as response:
                raw = response.read().decode()
            if any(value and value in raw for value in private_values):
                raise AssertionError("A test credential appeared in trace data")
            if has_payment_to_pricing(json.loads(raw).get("result", {})):
                print(f"Verified payment client -> pricing server; Jaeger trace {trace_id}")
                return
        except HTTPError as exc:
            if exc.code not in (404, 503):
                raise
        except (URLError, TimeoutError):
            pass
        time.sleep(1)
    raise AssertionError("Missing linked payment client and pricing server spans in Jaeger")
