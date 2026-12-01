# Native ledger migration contract

The fixtures execute the current Expo removeLedger function and compare every
result with the native Kotlin implementation. The rename fixtures follow the
Expo store's merge of the name, icon and color. Both checks run without an
emulator.

From the repository root, run:

    bash apps/android-native/tools/ledger-contract/run.sh \
      packages/core/src/utils/ledgers.ts \
      /path/to/gradle-9.5.0/lib \
      /path/to/json-20250517.jar

The verification uses Node.js 22+, Java 17+, a Gradle distribution's Kotlin
compiler, and org.json:json. Android uses the platform JSON implementation in
the app.

The cases cover implicit default ledgers, multiple groups of the same kind,
orphaned accounts and transfers, explicit owners overriding business scope,
colliding scoped budgets, goal and purchase scopes, and preserved metadata.
Categories and recurring items remain global in the Expo schema. They are
copied intact, including any unknown properties present in an imported file.

For a later run against Android SQLite, record the attachment generation and
ordered transaction IDs, then install a test-only SQLite trigger in a synthetic
package that aborts a finance_transactions INSERT matching the destination group.
Expect the deletion to fail, and confirm the previous group list, balances,
owner indexes, transaction IDs and attachment generation are identical to the
fixture before the call. Remove the trigger and apply the same deletion again.
Query the destination via listTransactions and compare the IDs and metadata
with the contract fixtures. Rename and valid delete keep all transaction
positions and attachment generation; the user-facing picker controls the
selected UI group independently.
