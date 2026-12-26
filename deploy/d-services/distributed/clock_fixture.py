"""D-only XXL-JOB trigger fixture. Stop when a real admin is configured."""

import json
import os
import time
from urllib.request import Request, urlopen

PERIODS = {"dReconcile": 60, "dFollowup": 10, "dRetry": 3}


def trigger(name):
    now = time.time_ns() // 1_000_000
    body = dict(
        jobId=list(PERIODS).index(name) + 1,
        executorHandler=name,
        executorParams="",
        executorBlockStrategy="DISCARD_LATER",
        executorTimeout=220,
        logId=now * 10 + list(PERIODS).index(name),
        logDateTime=now,
        glueType="BEAN",
        broadcastIndex=0,
        broadcastTotal=1,
    )
    request = Request(
        "http://lab:9999/run",
        json.dumps(body).encode(),
        {"XXL-JOB-ACCESS-TOKEN": os.environ["D_XXL_TOKEN"], "Content-Type": "application/json"},
    )
    with urlopen(request, timeout=5) as reply:
        if json.load(reply)["code"] != 200:
            raise RuntimeError("Executor did not accept task")


if __name__ == "__main__" and not os.environ.get("D_XXL_ADMIN"):
    due = dict.fromkeys(PERIODS, 0)
    while True:
        for task, seconds in PERIODS.items():
            if time.monotonic() >= due[task]:
                try:
                    trigger(task)
                except (OSError, ValueError, KeyError, RuntimeError) as problem:
                    print(task, type(problem).__name__)
                due[task] = time.monotonic() + seconds
        time.sleep(1)
