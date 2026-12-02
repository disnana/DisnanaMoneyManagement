"""Generate deterministic synthetic finance data for both apps."""

import argparse
from contextlib import closing
from datetime import datetime
from hashlib import sha256
import json
from pathlib import Path
import sqlite3


def write_database(path, state):
    with path.open("xb"):
        pass
    with closing(sqlite3.connect(path)) as database, database:
        database.executescript("""
            PRAGMA user_version = 1;
            CREATE TABLE finance_snapshot (singleton INTEGER PRIMARY KEY CHECK (singleton = 1), data TEXT NOT NULL);
            CREATE TABLE finance_transactions (
              id TEXT PRIMARY KEY, date TEXT NOT NULL, ledger_id TEXT NOT NULL, account_id TEXT NOT NULL,
              destination_id TEXT, position REAL NOT NULL, data TEXT NOT NULL
            );
            CREATE INDEX finance_tx_date ON finance_transactions(date DESC, position);
            CREATE INDEX finance_tx_ledger ON finance_transactions(ledger_id, date DESC, position);
            CREATE INDEX finance_tx_source ON finance_transactions(account_id, date DESC, position);
            CREATE INDEX finance_tx_destination ON finance_transactions(destination_id, date DESC, position);
        """)
        metadata = {key: value for key, value in state.items() if key != "transactions"}
        database.execute("INSERT INTO finance_snapshot VALUES (1, ?)", (json.dumps(metadata, ensure_ascii=False),))
        database.executemany("INSERT INTO finance_transactions VALUES (?, ?, ?, ?, ?, ?, ?)", (
            (tx["id"], tx["date"], tx["ledgerId"], tx["accountId"], tx.get("toAccountId"), index,
             json.dumps(tx, ensure_ascii=False, separators=(",", ":")))
            for index, tx in enumerate(state["transactions"])
        ))
        if database.execute("PRAGMA quick_check").fetchone() != ("ok",):
            raise ValueError("The fixture failed SQLite integrity verification")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--month", default=datetime.now().strftime("%Y-%m"), help="Use the test device's current month")
    parser.add_argument("--rows", type=int, default=1000)
    parser.add_argument("--through-day", type=int, default=28, help="Latest day to include (1–28); cap at the test device's current day")
    parser.add_argument("--sqlite", action="store_true", help="Write the shared SQLite schema instead of a JSON backup")
    parser.add_argument("--second-account", action="store_true", help="Add an account for navigation tests")
    args = parser.parse_args()
    try:
        month = datetime.strptime(args.month, "%Y-%m").strftime("%Y-%m")
    except ValueError:
        parser.error("--month must be YYYY-MM")
    if month != args.month or not 0 <= args.rows <= 100_000 or not 1 <= args.through_day <= 28:
        parser.error("Use an exact YYYY-MM month, 0–100000 rows and a day in 1–28")

    transactions = []
    for index in range(args.rows):
        kind = "income" if index % 3 == 0 else "expense"
        transactions.append({
            "id": f"bench-tx-{index}", "date": f"{month}-{index % args.through_day + 1:02}",
            "type": kind, "amount": index % 3000 + 1, "accountId": "bench-bank",
            "categoryId": "salary" if kind == "income" else "food", "ledgerId": "personal",
            "title": f"{'コーヒー領収書' if index % 101 == 0 else '合成取引'} {index}",
        })
    initial_balance = 100_000_000
    document = {
        "format": "dmm-finance-backup", "version": 1, "createdAt": f"{month}-01T00:00:00.000Z",
        "state": {
            "accounts": [{"id": "bench-bank", "name": "合成銀行", "type": "bank", "ledgerId": "personal",
                          "initialBalance": initial_balance}],
            "transactions": transactions, "budgets": [], "recurringItems": [], "savingsGoals": [],
        },
    }
    if args.second_account:
        document["state"]["accounts"].append({
            "id": "bench-cash", "name": "合成財布", "type": "cash", "ledgerId": "personal", "initialBalance": 0,
        })
    if args.sqlite:
        write_database(args.output, document["state"])
        data = args.output.read_bytes()
    else:
        data = json.dumps(document, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        with args.output.open("xb") as output:
            output.write(data)
    income = sum(row["amount"] for row in transactions if row["type"] == "income")
    expense = sum(row["amount"] for row in transactions if row["type"] == "expense")
    print(json.dumps({
        "sha256": sha256(data).hexdigest(), "bytes": len(data), "month": month, "transactions": args.rows,
        "income": income, "expense": expense, "net": income - expense,
        "account_balance_all_dates": initial_balance + income - expense,
        "query": "ｺｰﾋｰ", "query_matches": (args.rows + 100) // 101,
    }, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
