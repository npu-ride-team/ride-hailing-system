"""Compare the daily income access path on two identical, disposable MySQL datasets."""

import sys
import tempfile
from pathlib import Path

SERVICE = Path(__file__).resolve().parent
sys.path.insert(0, str(SERVICE.parents[1] / "deploy/d-services"))
from mysql_lab import MysqlLab


def measure():
    with tempfile.TemporaryDirectory() as tmp:
        lab = MysqlLab(tmp)
        try:
            lab.start()

            def sql(statement):
                return lab.cli(statement, database="payment").stdout.decode().strip()

            sql((SERVICE / "src/main/resources/db/migration/V1__accounts.sql").read_bytes())
            sql("""INSERT INTO wallets(owner_id)
                WITH RECURSIVE n(i) AS (SELECT 1 UNION ALL SELECT i+1 FROM n WHERE i<100)
                SELECT i FROM n""")
            sql("""INSERT INTO entries(owner_id,delta_fen,kind,reference_id,created_at)
                WITH RECURSIVE n(i) AS (SELECT 0 UNION ALL SELECT i+1 FROM n WHERE i<999)
                SELECT owner_id,100,IF(MOD(i,4)=0,'INCOME','DEMO_TOPUP'),CAST(i AS CHAR),
                TIMESTAMPADD(HOUR,i,'2026-01-01 00:00:00') FROM wallets CROSS JOIN n""")
            query = (
                "SELECT COALESCE(SUM(delta_fen),0) FROM entries WHERE owner_id=50 "
                "AND kind='INCOME' AND created_at>='2026-01-10' AND created_at<'2026-01-11'"
            )
            print(
                "MySQL version",
                sql("SELECT VERSION()"),
                "rows",
                sql("SELECT COUNT(*) FROM entries"),
            )
            for stage in ("before", "after"):
                if stage == "after":
                    sql("CREATE INDEX ix_entry_owner_kind_date ON entries(owner_id,kind,created_at)")
                sql("ANALYZE TABLE entries")
                print(stage, "fen", sql(query))
                print(sql("EXPLAIN ANALYZE " + query))
        finally:
            lab.close()


if __name__ == "__main__":
    measure()
