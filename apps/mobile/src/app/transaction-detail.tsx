import { Pressable, Text, View } from 'react-native';
import { Stack, router, useLocalSearchParams } from 'expo-router';
import { SymbolView, type SymbolViewProps } from 'expo-symbols';
import { getCategoryById } from '@dmm/core/data/categories';
import { formatFullDate, formatJPY, formatSignedJPY } from '@dmm/core/utils/format';
import { categoryIcon } from '@/lib/categoryIcons';
import { tick } from '@/lib/haptics';
import { useFinance } from '@/lib/store';
import { usePalette } from '@/lib/theme';
import { transactionAttachmentsAvailable } from '@/lib/transactionAttachments';
import { CardSurface } from '@/ui/CardSurface';
import { Group, IconBadge, Screen, SectionTitle } from '@/ui/kit';
import { TransactionImages } from '@/ui/TransactionImages';

const typeLabels = { income: '収入', expense: '支出', transfer: '振替' };

export default function TransactionDetailScreen() {
  const { id } = useLocalSearchParams<{ id?: string }>();
  const { state, accountNameMap } = useFinance();
  const p = usePalette();
  const transaction = typeof id === 'string' ? state.transactions.find((row) => row.id === id) : undefined;
  const category = transaction && getCategoryById(transaction.categoryId, state.customCategories);
  const account = transaction && accountNameMap[transaction.accountId];
  const destination = transaction?.toAccountId && accountNameMap[transaction.toAccountId];
  const transfer = transaction?.type === 'transfer';
  const amountColor = transaction?.type === 'income' ? p.income : transaction?.type === 'expense' ? p.danger : p.text;
  const memo = transaction?.memo?.trim();

  return (
    <>
      <Stack.Screen options={{
        title: '取引の詳細',
        headerRight: transaction ? () => (
          <Pressable accessibilityRole="button" onPress={() => {
            tick();
            router.push({ pathname: '/add', params: { id: transaction.id } });
          }} style={({ pressed }) => ({
            minHeight: 44, flexDirection: 'row', alignItems: 'center', gap: 5, paddingHorizontal: 8,
            opacity: pressed ? 0.65 : 1,
          })}>
            <SymbolView name={{ ios: 'pencil', android: 'edit' }} size={16} tintColor={p.tint} />
            <Text style={{ color: p.tint, fontSize: 15, fontWeight: '600' }}>編集</Text>
          </Pressable>
        ) : undefined,
      }} />
      <Screen>
        {transaction && category ? (
          <>
            <CardSurface style={{ padding: 16, gap: 12 }}>
              <View style={{ flexDirection: 'row', alignItems: 'center', gap: 12 }}>
                <IconBadge name={categoryIcon(category.icon ?? transaction.categoryId)} color={category.color} />
                <View style={{ flex: 1, gap: 3 }}>
                  <Text accessibilityRole="header" style={{ color: p.text, fontSize: 20, fontWeight: '700' }}>{transaction.title}</Text>
                  <Text style={{ color: p.textSecondary, fontSize: 13 }}>
                    {formatFullDate(transaction.date)} · {typeLabels[transaction.type]}
                  </Text>
                </View>
              </View>
              <Text style={{ color: amountColor, fontSize: 30, fontWeight: '700', fontVariant: ['tabular-nums'] }}>
                {transaction.amount === 0 ? formatJPY(0) : formatSignedJPY(transaction.amount, transaction.type)}
              </Text>
            </CardSurface>
            <Group>
              <DetailField label={transfer ? '振替元' : '口座'} value={account || '不明な口座'}
                icon={{ ios: 'wallet.bifold', android: 'account_balance_wallet' }} />
              {transfer ? (
                <DetailField label="振替先" value={destination || '不明な口座'}
                  icon={{ ios: 'arrow.right', android: 'arrow_forward' }} />
              ) : (
                <DetailField label="カテゴリ" value={category.name} icon={{ ios: 'tag', android: 'sell' }} />
              )}
              {transaction.transferFee ? (
                <DetailField label="振替手数料" value={formatJPY(transaction.transferFee)}
                  icon={{ ios: 'yensign', android: 'currency_yen' }} />
              ) : null}
              {transaction.pointUsed ? (
                <DetailField label="ポイント充当" value={formatJPY(transaction.pointUsed)}
                  icon={{ ios: 'star', android: 'star' }} />
              ) : null}
              {memo ? (
                <DetailField label="メモ" value={memo} icon={{ ios: 'note.text', android: 'notes' }} />
              ) : null}
            </Group>
            {transactionAttachmentsAvailable ? (
              <>
                <SectionTitle>添付画像</SectionTitle>
                <TransactionImages key={transaction.id} id={transaction.id} compact />
              </>
            ) : null}
          </>
        ) : <Text style={{ color: p.textSecondary }}>取引が見つかりません。</Text>}
      </Screen>
    </>
  );
}

function DetailField({ label, value, icon }: { label: string; value: string; icon: SymbolViewProps['name'] }) {
  const p = usePalette();
  return (
    <View style={{ flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 16, paddingVertical: 10 }}>
      <IconBadge name={icon} color={p.tint} size={32} />
      <View style={{ flex: 1, gap: 3 }}>
        <Text style={{ color: p.textSecondary, fontSize: 13 }}>{label}</Text>
        <Text style={{ color: p.text, fontSize: 16, fontWeight: '600' }}>{value}</Text>
      </View>
    </View>
  );
}
