"""Train simple classification trees on the fare specification, then probe learned boundaries.
Only local integer examples are generated. No model output is evaluated as program code.
"""

from fractions import Fraction
from math import floor
from pathlib import Path
from random import Random
from sklearn.tree import DecisionTreeClassifier


def expected(km, minute, metres, seconds):
    # Independent rational oracle. One final half-up rounding, 1000 fen includes 3000 m.
    charge = Fraction(max(0, metres - 3000) * km, 1000) + Fraction(seconds * minute, 60)
    return 1000 + floor(charge + Fraction(1, 2))


def generate(km, minute, seed):
    rng = Random(seed)
    examples = {(rng.randrange(2500, 6001), rng.randrange(0, 241)) for _ in range(300)}
    # Model predicts whether the first charge above base has been reached. Then
    # extend to regions where the amount crosses successive integer thresholds.
    for limit in (1000, 1001, 1005, 1010, 1020, 1100):
        x = sorted(examples)
        y = [expected(km, minute, *v) > limit for v in x]
        if len(set(y)) == 1:
            continue
        tree = DecisionTreeClassifier(max_depth=5, random_state=seed).fit(x, y).tree_
        for feature, threshold in zip(tree.feature, tree.threshold):
            if feature < 0:
                continue
            for other in [0, 1, 30, 60] if feature == 0 else [2999, 3000, 3001, 3500]:
                for value in (floor(threshold) - 1, floor(threshold), floor(threshold) + 1):
                    if value >= 0:
                        examples.add((value, other) if feature == 0 else (other, value))
    return examples


if __name__ == "__main__":
    target = Path(__file__).resolve().parents[3] / "services/pricing/target/quality/learned-cases.csv"
    target.parent.mkdir(parents=True, exist_ok=True)
    count = 0
    with target.open("w", encoding="ascii") as output:
        for km, minute in [(0, 1), (1, 0), (1, 1), (200, 10), (350, 19)]:
            for metres, seconds in sorted(generate(km, minute, 43)):
                print(
                    km,
                    minute,
                    metres,
                    seconds,
                    expected(km, minute, metres, seconds),
                    sep=",",
                    file=output,
                )
                count += 1
    assert count > 1500
    print("Generated", count, "cases for LearnedCasesTest")
