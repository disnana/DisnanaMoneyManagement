# Native Monemy repository QA

Use a separate package dev.dmm.monemyrepositoryprobe and the fixture Activity
above on Android API 26 or later. Include the native data package using the same
compiler and libraries as the product. Run the fixture once against fresh
synthetic package storage and read the ManeMonemyProbe log tag.

The fixture checks an Expo-format legacy Monemy ID, a valid zero-yen CSV row,
ordered append, immutable existing IDs, and retained attachment generation. It
uses a SQLite trigger to abort category metadata after the transaction records
have been inserted. No category or transaction from the failed import should
survive, and the identical preview should remain applicable after removing the
trigger. A second positive attempt must be rejected as stale, and a fresh preview
must identify all three original CSV rows as duplicates. An unrelated ledger edit
and an identical ledger restore that changes only the attachment generation each
invalidate their approved preview.

Expected markers MONEMY_LEGACY_DEDUP_AND_ZERO_PREVIEW_OK,
MONEMY_EXPENSE_AND_CATEGORY_ROLLBACK_OK,
MONEMY_LEDGER_AND_GENERATION_STALE_PREVIEW_OK, and MONEMY_REPOSITORY_OK.
