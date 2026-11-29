import { useMemo } from 'react';
import { creditHistoryRows, type CreditActivity, type CreditLot } from '@/lib/creditHistory';
import { Group, Row, SectionTitle } from '@/ui/kit';

const activityLabels = { grant: '付与', spend: '消費', reverse: '返金に伴う調整', expire: '有効期限切れ' };
const historyDate = new Intl.DateTimeFormat('ja-JP', {
  year: 'numeric', month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit', timeZone: 'Asia/Tokyo',
});

type CreditHistoryProps = {
  history: CreditActivity[] | null;
  expiredLots: CreditLot[] | null;
  throughAt: number | null;
  hasMore: boolean;
  loading: boolean;
  loadingMore: boolean;
  error: boolean;
  onLoadMore: () => void;
};

export function CreditHistoryPanel({
  history, expiredLots, throughAt, hasMore, loading, loadingMore, error, onLoadMore,
}: CreditHistoryProps) {
  const rows = useMemo(() => creditHistoryRows(history ?? [], expiredLots ?? [], throughAt), [history, expiredLots, throughAt]);
  return <>
    <SectionTitle>クレジット履歴</SectionTitle>
    <Group>
      {rows.map(({ id, at, kind, amount }) => <Row key={id} title={activityLabels[kind]}
        subtitle={`${historyDate.format(at)} · 日本時間`}
        right={`${kind === 'grant' ? '+' : '−'}${amount.toLocaleString('ja-JP')} CR`} />)}
      {!rows.length && !hasMore ? <Row title={loading ? '取得中…' : history === null ? '履歴を表示できません' : '利用履歴はありません'} /> : null}
      {hasMore ? <Row title={loadingMore ? '取得中…' : error ? '履歴を再読み込み' : '以前の履歴を表示'}
        subtitle={error ? '以前の履歴を取得できませんでした。' : undefined}
        onPress={loading || loadingMore ? undefined : onLoadMore} /> : null}
    </Group>
  </>;
}
