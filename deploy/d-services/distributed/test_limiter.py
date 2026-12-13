"""Exercise the exact Lua in Traffic.java against two fakeredis clients sharing a server."""
import concurrent.futures
import re
import secrets
import textwrap
import time
from pathlib import Path
from fakeredis import FakeRedis, FakeServer


def verify():
    java = Path(__file__).parent / "src/main/java/cn/npu/dlab/Traffic.java"
    script = textwrap.dedent(re.search(r'DefaultRedisScript<>\("""(.*?)"""',
                                       java.read_text(encoding="utf-8"), re.S).group(1))
    server = FakeServer()
    replicas = [FakeRedis(server=server), FakeRedis(server=server)]
    key = "d:window:quote:" + secrets.token_hex(8)

    def attempt(index):
        return replicas[index % 2].eval(script, 1, key)

    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        observed = list(pool.map(attempt, range(48)))
    assert sorted(observed) == list(range(1, 49))
    assert sum(n <= 30 for n in observed) == 30
    assert 0 < replicas[0].pttl(key) <= 10000
    assert replicas[1].eval(script, 1, key.replace(":quote:", ":payment:")) == 1
    replicas[1].pexpire(key, 10)
    time.sleep(0.1)
    assert replicas[0].get(key) is None
    assert attempt(0) == 1
    print("Lua validated via fakeredis: two clients, 30 admitted, 18 limited, fresh window after expiry.")


if __name__ == "__main__":
    verify()
