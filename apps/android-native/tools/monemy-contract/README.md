# Monemy CSV compatibility

This JVM check compares the native parser and planner with the original Expo TypeScript implementation, without an emulator or an Android build. It verifies canonical fingerprints, category IDs, matching legacy and current imports, memo and date handling, and input boundaries.

From the repository root, pass the Expo Monemy module, the Gradle distribution's `lib` directory, and an `org.json:json` jar. Node.js 22 and Java 17 or newer are required. Android supplies its own JSON classes at runtime.

```bash
bash apps/android-native/tools/monemy-contract/run.sh \
  packages/core/src/utils/monemyImport.ts \
  /path/to/gradle-9.5.0/lib \
  /path/to/json-20250517.jar
```
