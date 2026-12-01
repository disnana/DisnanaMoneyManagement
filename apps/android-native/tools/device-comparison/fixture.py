"""Generate a deterministic, synthetic Expo/Native finance backup. Runs on the host only."""

import argparse
from datetime import datetime
from hashlib import sha256
import json
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--month", default=datetime.now().strftime("%Y-%m"), help="Use the test device's current month")
    parser.add_argument("--rows", type=int, default=1000)
    parser.add_argument("--through-day", type=int, default=28, help="Latest day to include (1–28); cap at the test device's current day")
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
