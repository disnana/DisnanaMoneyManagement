import { openDatabaseSync, type SQLiteStatement } from 'expo-sqlite';
import { legacyFinanceKeys, readLegacyFinanceState, type FinanceStorage } from '@dmm/core/store/finance';
import { createFinanceDatabase } from '@dmm/core/store/financeDatabase';
import { kv } from './kv';
import { reconcileTransactionAttachments } from './transactionAttachments';

let repository: ReturnType<typeof createFinanceDatabase> | undefined;
function database() {
  if (repository) return repository;
  const connection = openDatabaseSync('dmm-finance.db', { useNewConnection: true });
  const statements = new Map<string, SQLiteStatement>();
  try {
    repository = createFinanceDatabase({
      exec: (sql) => connection.execSync(sql),
      run: (sql, ...bindings) => {
        let statement = statements.get(sql);
        if (!statement) {
          statement = connection.prepareSync(sql);
          statements.set(sql, statement);
        }
        statement.executeSync(...bindings);
      },
      all: (sql, ...bindings) => connection.getAllSync(sql, ...bindings),
    });
    return repository;
  } catch (error) {
    connection.closeSync();
    throw error;
  }
}

export const financeStorage: FinanceStorage = {
  loadState: () => {
    const state = database().load(() => readLegacyFinanceState(kv));
    if (state) reconcileTransactionAttachments(state.transactions, { startup: true });
    return state;
  },
  saveState: (state, change, receiptImageImport) => {
    database().save(state, change, receiptImageImport);
    reconcileTransactionAttachments(state.transactions, { updatedId: change?.id });
  },
  findReceiptImageImport: (key) => database().findReceiptImageImport(key),
  replaceState: (state) => {
    database().replace(state);
    reconcileTransactionAttachments(state.transactions);
  },
  clearLegacyCopies: () => kv.removeItems(legacyFinanceKeys),
};
