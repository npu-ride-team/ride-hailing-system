"""Exercise the public offline CLI from the Spring Boot distribution, against private on-disk H2 databases."""

import os
import subprocess
import sys
import tempfile
from pathlib import Path

SERVICE = Path(__file__).resolve().parent
ROOT = SERVICE.parents[1]


def check(jar):
    with tempfile.TemporaryDirectory(dir=SERVICE / "target") as directory:
        root = Path(directory)
        old = "jdbc:h2:file:" + (root / "legacy").as_posix() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE"
        new = "jdbc:h2:file:" + (root / "payment").as_posix() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE"
        script = root / "legacy.sql"
        script.write_text(
            (ROOT / "backend/src/main/resources/schema.sql").read_text(encoding="utf-8-sig")
            + """
SET REFERENTIAL_INTEGRITY FALSE;
INSERT INTO money_wallets(owner_id,balance) VALUES(7,17);
INSERT INTO money_payments(id,order_id,bill_id,passenger_id,driver_id,amount,channel,status,request_key)
 VALUES('p',9,'b',8,7,20,'ALIPAY','SUCCESS','key');
INSERT INTO money_refunds(id,payment_id,order_id,amount,status,reason,actor_id,request_key)
 VALUES('r','p',9,3,'SUCCESS','demo',1,'rkey');
INSERT INTO money_ledger(owner_id,delta,kind,reference_id)
 VALUES(7,20,'INCOME','p'),(7,-3,'REFUND_DEBIT','r');
""",
            encoding="utf-8",
        )

        def h2(main, url, *args):
            return subprocess.run(
                [
                    "java",
                    "-Dloader.main=org.h2.tools." + main,
                    "-cp",
                    str(jar),
                    "org.springframework.boot.loader.launch.PropertiesLauncher",
                    "-url",
                    url,
                    "-user",
                    "sa",
                    "-password",
                    "demo",
                    *args,
                ],
                check=True,
                capture_output=True,
            )

        h2("RunScript", old, "-script", str(script))
        env = dict(
            os.environ,
            LEGACY_DB_URL=old,
            LEGACY_DB_USER="sa",
            LEGACY_DB_PASSWORD="demo",
            DB_URL=new,
            DB_USER="sa",
            DB_PASSWORD="demo",
        )
        subprocess.run(["java", "-jar", str(jar), "--import-legacy"], env=env, check=True)
        sql = (
            "SELECT CASE WHEN (SELECT balance_fen FROM wallets WHERE owner_id=7)=1700 "
            "AND (SELECT SUM(delta_fen) FROM entries)=1700 AND "
            "(SELECT COUNT(*) FROM fund_journal WHERE owner_id=7)=2 AND "
            "(SELECT amount_fen FROM fund_journal WHERE kind='REFUND_DEBIT' AND reference_id='r')=300 AND "
            "(SELECT COUNT(*) FROM fund_holds)=0 AND "
            "(SELECT amount_fen FROM refunds WHERE id='r')=300 THEN 'IMPORT_OK' ELSE 'MISMATCH' END AS result"
        )
        result = h2("Shell", new, "-sql", sql)
        if b"IMPORT_OK" not in result.stdout:
            raise RuntimeError("Historical values do not match")
        print("Verified historical wallet and ledger 1700 fen, refund 300 fen, two journal entries and no open hold.")


if __name__ == "__main__":
    check(Path(sys.argv[1]).resolve() if len(sys.argv) > 1 else SERVICE / "target/payment-service.jar")
