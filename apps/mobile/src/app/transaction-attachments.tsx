import { Text, View } from 'react-native';
import { Stack, useLocalSearchParams } from 'expo-router';
import { formatShortDate } from '@dmm/core/utils/format';
import { useFinance } from '@/lib/store';
import { usePalette } from '@/lib/theme';
import { transactionAttachmentsAvailable } from '@/lib/transactionAttachments';
import { Screen } from '@/ui/kit';
import { TransactionImages } from '@/ui/TransactionImages';

export default function TransactionAttachmentsScreen() {
  const { id } = useLocalSearchParams<{ id?: string }>();
  const { state } = useFinance();
  const p = usePalette();
  const transaction = typeof id === 'string' ? state.transactions.find((row) => row.id === id) : undefined;
  return <>
    <Stack.Screen options={{ title: '添付画像' }} />
    <Screen>
      {transaction && transactionAttachmentsAvailable ? (
        <>
          <View style={{ gap: 4, paddingHorizontal: 4 }}>
            <Text accessibilityRole="header" style={{ color: p.text, fontSize: 20, fontWeight: '700' }}>{transaction.title}</Text>
            <Text style={{ color: p.textSecondary, fontSize: 14 }}>{formatShortDate(transaction.date)}</Text>
          </View>
          <TransactionImages key={transaction.id} id={transaction.id} />
        </>
      ) : (
        <Text style={{ color: p.textSecondary }}>
          {transactionAttachmentsAvailable ? '取引が見つかりません。' : 'この端末では画像を添付できません。'}
        </Text>
      )}
    </Screen>
  </>;
}
