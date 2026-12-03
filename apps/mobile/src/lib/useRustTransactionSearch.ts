import { useEffect, useMemo, useState } from 'react';
import type { CategoryDef, Transaction } from '@dmm/core/types/finance';
import { openRustFinanceIndex, rustFinanceAvailable, type RustFinanceIndex } from './rustFinance';

const minimumIndexedRows = 5000;

type IndexState = {
  rows: readonly Transaction[];
  categories: readonly CategoryDef[] | undefined;
  names: Readonly<Record<string, string>>;
  index: RustFinanceIndex;
};

export function useRustTransactionSearch(
  rows: readonly Transaction[],
  categories: readonly CategoryDef[] | undefined,
  names: Readonly<Record<string, string>>,
  query: string,
  fallback: (rows: readonly Transaction[], query: string) => readonly Transaction[],
) {
  const enabled = rustFinanceAvailable && Boolean(query) && rows.length >= minimumIndexedRows;
  const [built, setBuilt] = useState<IndexState>();
  const [latest, setLatest] = useState<{ index: RustFinanceIndex; matches: readonly Transaction[] | null }>();
  const active = enabled && built && built.rows === rows && built.categories === categories && built.names === names
    ? built.index : undefined;

  useEffect(() => {
    if (!enabled) {
      setBuilt(undefined);
      setLatest(undefined);
      return;
    }
    const controller = new AbortController();
    let retained: RustFinanceIndex | null = null;
    const start = setTimeout(() => {
      void openRustFinanceIndex(rows, categories, names, controller.signal).then((index) => {
        if (controller.signal.aborted) {
          if (index) void index.close().catch(() => {});
        } else if (index) {
          retained = index;
          setBuilt({ rows, categories, names, index });
        }
      }).catch(() => {});
    }, 150);
    return () => {
      controller.abort();
      clearTimeout(start);
      if (retained) void retained.close().catch(() => {});
    };
  }, [enabled, rows, categories, names]);

  useEffect(() => {
    if (!active) return;
    let canceled = false;
    void active.search(query).then((positions) => {
      if (!canceled) setLatest({ index: active, matches: positions?.map((i) => rows[i]) ?? null });
    }).catch(() => {
      if (!canceled) setLatest({ index: active, matches: null });
    });
    return () => { canceled = true; };
  }, [active, query, rows]);

  return useMemo(() => {
    if (active && latest?.index === active && latest.matches) return latest.matches;
    return fallback(rows, query);
  }, [active, latest, fallback, rows, query]);
}
