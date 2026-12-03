import { useEffect, useMemo, useRef, useState } from 'react';
import type { CategoryDef, Transaction } from '@dmm/core/types/finance';
import { openRustFinanceIndex, rustFinanceAvailable, type RustFinanceIndex } from './rustFinance';

import { finishSearchTiming, recordSearchTiming, startSearchTiming, useRustSearchEnabled } from './performanceDiagnostics';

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
  const rustSearchEnabled = useRustSearchEnabled();
  const enabled = rustFinanceAvailable && rustSearchEnabled && Boolean(query) && rows.length >= minimumIndexedRows;
  const [built, setBuilt] = useState<IndexState>();
  const [latest, setLatest] = useState<{ index: RustFinanceIndex; query: string; matches: readonly Transaction[] | null }>();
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
      const timing = startSearchTiming();
      void openRustFinanceIndex(rows, categories, names, controller.signal).then((index) => {
        if (controller.signal.aborted) {
          if (index) void index.close().catch(() => {});
        } else if (index) {
          recordSearchTiming('rustIndex', rows.length, finishSearchTiming(timing));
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
    const timing = startSearchTiming();
    void active.search(query).then((positions) => {
      if (canceled) return;
      const matches = positions?.map((i) => rows[i]) ?? null;
      if (matches) recordSearchTiming('rustSearch', rows.length, finishSearchTiming(timing));
      setLatest({ index: active, query, matches });
    }).catch(() => {
      if (!canceled) setLatest({ index: active, query, matches: null });
    });
    return () => { canceled = true; };
  }, [active, query, rows]);

  const result = useMemo(() => {
    if (active && latest?.index === active && latest.query === query && latest.matches) {
      return { rows: latest.matches };
    }
    const start = query ? startSearchTiming() : undefined;
    return { rows: fallback(rows, query), timing: finishSearchTiming(start), rowCount: rows.length };
  }, [active, latest, fallback, rows, query]);

  const recorded = useRef<typeof result | undefined>(undefined);
  useEffect(() => {
    if (result.timing && recorded.current !== result) {
      recorded.current = result;
      recordSearchTiming('typescript', result.rowCount, result.timing);
    }
  }, [result]);
  return result.rows;
}
