"""Inspect the current-rate lookup on an isolated MySQL 8 dataset."""

from pathlib import Path
import sys
import tempfile

SERVICE = Path(__file__).resolve().parent
sys.path.insert(0, str(SERVICE.parents[1] / "deploy/d-services"))
from mysql_lab import MysqlLab


def measure():
    with tempfile.TemporaryDirectory(prefix="ride-pricing-plan-") as folder:
        lab = MysqlLab(folder)

        def sql(statement):
            return lab.cli(statement, database="pricing").stdout.decode().strip()

        try:
            lab.start()
            sql((SERVICE / "src/main/resources/db/migrations/V1__pricing.sql").read_bytes())
            sql("""INSERT INTO pricing_city(code, name, enabled)
                   WITH RECURSIVE cities(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM cities WHERE i<10)
                   SELECT CONCAT('C', i), CONCAT('City ', i), TRUE FROM cities""")
            sql("""INSERT INTO pricing_rule
                   WITH RECURSIVE versions(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM versions WHERE i<1000)
                   SELECT CONCAT(code, '-', i), code, 'STANDARD', i, 1000, 3000, 200, 10
                   FROM pricing_city CROSS JOIN versions""")
            sql("ANALYZE TABLE pricing_rule")
            query = (
                "SELECT * FROM pricing_rule WHERE city_code='C5' AND vehicle_type='STANDARD' "
                "ORDER BY rule_version DESC LIMIT 1"
            )
            assert sql(query).split("\t")[0] == "C5-1000"
            print("MySQL", sql("SELECT VERSION()"), "rules", sql("SELECT COUNT(*) FROM pricing_rule"))
            print(sql("EXPLAIN ANALYZE " + query).replace("\\n", "\n"))
        finally:
            lab.close()


if __name__ == "__main__":
    measure()
