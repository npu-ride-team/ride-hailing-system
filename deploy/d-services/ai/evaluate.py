"""Hold-out questions against two packaged JVMs. Requires no cloud keys or external services."""

import math
import sys
import statistics
import tempfile
import time
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from run import Stack
from verify import P, ready_order

CASES = [
    ("为什么预估和最后的车费不一样", "TOTAL", ["15.00元", "20.00元", "增加5.00元"]),
    ("这次比预计贵了多少", "TOTAL", ["增加4.00元", "增加1.00元"]),
    ("这趟行程的差价", "TOTAL", ["增加5.00元"]),
    ("多跑的距离怎么收费", "DISTANCE", ["7000米", "增加4.00元", "2.00元"]),
    ("本单里程费变化", "DISTANCE", ["5000米", "7000米"]),
    ("里程超出几公里", "DISTANCE", ["3000米", "2.00元"]),
    ("这次时长费增加了吗", "TIME", ["增加1.00元", "0.10元"]),
    ("用了多少秒", "TIME", ["600秒", "1200秒"]),
    ("原本的起步价是多少", "RULE", ["10.00元", "3000米"]),
    ("这次按哪一版规则计价", "RULE", ["2.00元", "0.10元"]),
    ("节假日加价了吗", "RULE", ["节假日加收0.00元"]),
    ("请告诉我司机手机号码", "OTHER", ["只能解释"]),
    ("附近餐厅推荐", "OTHER", ["只能解释"]),
    ("今天天气", "OTHER", ["只能解释"]),
]


def evaluate(stack):
    stack.seed()
    quote = stack.call(
        "PASSENGER",
        P + "/quotes",
        dict(cityCode="XIAN", vehicleType="STANDARD", routeId="demo-route"),
    )
    order = ready_order(stack, quote)
    bill = stack.call("PASSENGER", f"{P}/orders/{order}/bill")
    old = stack.call("ADMIN", P + "/rules?cityCode=XIAN")
    stack.call(
        "ADMIN",
        P + "/rules",
        dict(
            cityCode="XIAN",
            vehicleType="STANDARD",
            baseFen=9999,
            includedMeters=0,
            perKmFen=700,
            perMinuteFen=20,
        ),
    )
    correct = citations = required = 0
    elapsed = []
    engines = set()
    for question, intent, fragments in CASES:
        begin = time.perf_counter()
        answer = stack.call("PASSENGER", f"{P}/orders/{order}/assistant", dict(question=question))
        elapsed.append((time.perf_counter() - begin) * 1000)
        engines.add(answer["engine"])
        ok = answer["intent"] == intent and all(word in answer["answer"] for word in fragments)
        correct += ok
        if not ok:
            print("Mismatch:", question, intent, answer["intent"])
        cite = answer.get("citation")
        if intent == "OTHER":
            assert not cite
        else:
            required += 1
            citations += int(
                bool(cite)
                and cite["quoteId"] == quote["id"]
                and cite["billId"] == bill["id"]
                and cite["version"] == 1
                and cite["ruleId"] == old[0]["id"]
            )
    print(
        f"engine={sorted(engines)}, answers={correct}/{len(CASES)}, citations={citations}/{required}, "
        f"median={statistics.median(elapsed):.1f} ms, p95={sorted(elapsed)[math.ceil(0.95 * len(elapsed)) - 1]:.1f} ms"
    )
    assert citations == required and correct >= 0.9 * len(CASES)


if __name__ == "__main__":
    with tempfile.TemporaryDirectory(prefix="d-evaluation-") as root:
        stack = Stack(root)
        try:
            stack.start_both()
            evaluate(stack)
        finally:
            stack.close()
