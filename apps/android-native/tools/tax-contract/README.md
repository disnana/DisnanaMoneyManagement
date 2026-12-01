# Expo and native Android annual tax contract

The sample runs Expo's existing TypeScript summary and CSV writer, then runs the native tax
helpers compiled from the Kotlin screen on the JVM. It compares annual and business-ledger
totals, income and accounting-subject breakdowns, year filtering, inheritance of a zero
exemption, and the exact CSV bytes. The synthetic fixture includes Japanese text, quotes
and newlines, transfer fees, withholding, and excluded advance/reimbursement rows.

Use Node.js with the repository dependencies, Java 17 or newer, a Gradle 9.5 distribution's
`lib` directory, and an `org.json:json` jar. Android supplies its own JSON implementation;
the jar is only for this JVM check. Set `MANE_NODE_MODULES` when using dependencies from a
separate checkout.

```sh
bash apps/android-native/tools/tax-contract/run.sh \
  /path/to/gradle-9.5.0/lib /path/to/json-20250517.jar
```
