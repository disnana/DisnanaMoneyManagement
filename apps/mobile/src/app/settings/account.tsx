import { useCallback, useState, type ComponentProps } from 'react';
import { AccessibilityInfo, Alert, Image, Pressable, Text, View } from 'react-native';
import { setStringAsync } from 'expo-clipboard';
import { SymbolView } from 'expo-symbols';
import { Stack, useFocusEffect } from 'expo-router';
import { accountAvailable, loadMoreAndroidCreditHistory, refreshAndroidAccount, signInAndroidAccount, signOutAndroidAccount, useAndroidAccount, type CreditLot } from '@/lib/androidAccount';
import { usePalette } from '@/lib/theme';
import { Group, IconBadge, Row, Screen, SectionTitle } from '@/ui/kit';
import { receiptSupported } from '@/lib/receiptDraftFiles';
import { ReceiptDiagnosticsPanel } from '@/ui/ReceiptDiagnosticsPanel';
import { CreditHistoryPanel } from '@/ui/CreditHistoryPanel';

const mascot = require('../../../assets/launcher-icons/smile_mint.png');

const expiryFormatter = new Intl.DateTimeFormat('ja-JP', {
  year: 'numeric', month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit',
  timeZone: 'Asia/Tokyo',
});

function groupByExpiry(lots: readonly CreditLot[]) {
  const groups = new Map<number, number>();
  for (const lot of lots) {
    const expires = lot.expires_at_ms ?? 0;
    groups.set(expires, (groups.get(expires) ?? 0) + lot.amount);
  }
  return [...groups].sort(([left], [right]) => (left || Infinity) - (right || Infinity));
}

function SupportIdentifier({ label, value, busy, icon }: {
  label: string; value: string | null; busy: boolean; icon: ComponentProps<typeof IconBadge>['name'];
}) {
  const p = usePalette();
  const [copiedValue, setCopiedValue] = useState<string | null>(null);
  const copied = value !== null && copiedValue === value;

  async function copy() {
    if (!value) return;
    try {
      if (!await setStringAsync(value, { android: { isSensitive: true } })) throw new Error('Clipboard unavailable');
      setCopiedValue(value);
      AccessibilityInfo.announceForAccessibility(`${label}をコピーしました`);
    } catch {
      Alert.alert('コピーできませんでした');
    }
  }

  return (
    <View style={{ flexDirection: 'row', alignItems: 'center', paddingHorizontal: 16, paddingVertical: 6, gap: 12 }}>
      <IconBadge name={icon} color={p.tint} />
      <View style={{ flex: 1, minWidth: 0, gap: 3, paddingVertical: 4 }}>
        <Text style={{ color: p.text, fontSize: 16, fontWeight: '600' }}>{label}</Text>
        <Text style={{ color: p.textSecondary, fontSize: 14, fontVariant: ['tabular-nums'] }}>
          {value ?? (busy ? '取得中…' : '取得できません')}
        </Text>
      </View>
      {value ? (
        <Pressable accessibilityRole="button" accessibilityLabel={`${label}をコピー`} onPress={() => void copy()}
          style={({ pressed }) => ({
            minWidth: 48, minHeight: 48, alignItems: 'center', justifyContent: 'center',
            borderRadius: 24, backgroundColor: pressed ? p.fill : 'transparent',
          })}>
          <SymbolView name={copied ? { ios: 'checkmark', android: 'check' } : { ios: 'doc.on.doc', android: 'content_copy' }}
            size={19} tintColor={copied ? p.tint : p.textSecondary} />
        </Pressable>
      ) : null}
    </View>
  );
}

function ExpiryRows({ lots }: { lots: readonly CreditLot[] }) {
  return groupByExpiry(lots).map(([expires, amount]) => (
    <Row key={expires} compact title={expires === 0 ? '有効期限なし' : expiryFormatter.format(expires)}
      subtitle={expires === 0 ? undefined : '有効期限 · 日本時間'}
      right={`${amount.toLocaleString('ja-JP')} CR`} />
  ));
}

export default function AccountSettings() {
  const p = usePalette();
  const {
    signedIn, accountId, issuerNodeID, credits, lots, expiredLots, history, historyCursor, historyThroughAt,
    historyLoadingMore, historyError, busy, message,
  } = useAndroidAccount();
  useFocusEffect(useCallback(() => {
    void refreshAndroidAccount();
  }, []));

  return (
    <>
      <Stack.Screen options={{ title: 'アカウント' }} />
      <Screen>
        {!accountAvailable ? (
          <Text style={{ color: p.textSecondary }}>
            Googleログインは、認証先を設定したAndroidのテストビルドで使えます。
          </Text>
        ) : signedIn ? (
          <>
            <Group>
              <Row title="Googleアカウント" right="ログイン済み" icon={{ ios: 'person.crop.circle', android: 'account_circle' }} />
              <SupportIdentifier label="アカウントID" value={accountId} busy={busy}
                icon={{ ios: 'person.text.rectangle', android: 'badge' }} />
              <SupportIdentifier label="担当ノード" value={issuerNodeID} busy={busy}
                icon={{ ios: 'server.rack', android: 'dns' }} />
              <Row title="再読み込み" icon={{ ios: 'arrow.clockwise', android: 'refresh' }}
                onPress={busy ? undefined : refreshAndroidAccount} />
            </Group>
            <SectionTitle>AIレシート</SectionTitle>
            <Group>
              <Row title="クレジット残高" icon={{ ios: 'wallet.pass', android: 'account_balance_wallet' }}
                right={credits === null ? (busy ? '取得中…' : '取得できません') : `${credits.toLocaleString('ja-JP')} CR`} />
            </Group>
            {receiptSupported ? <ReceiptDiagnosticsPanel /> : null}
            {credits !== null && credits > 0 ? <>
              <SectionTitle>利用可能なCRの有効期限</SectionTitle>
              <Group>{lots?.length ? <ExpiryRows lots={lots} /> : <Row compact title="有効期限を表示できません" />}</Group>
            </> : null}
            <Text style={{ color: p.textSecondary }}>
              販売時は、公式サイトで購入したクレジットが同じGoogleアカウントの残高に反映されます。
            </Text>
            <CreditHistoryPanel history={history} expiredLots={expiredLots} throughAt={historyThroughAt}
              hasMore={historyCursor !== null} loading={busy} loadingMore={historyLoadingMore} error={historyError}
              onLoadMore={() => void loadMoreAndroidCreditHistory()} />
            <Group>
              <Row title="ログアウト" onPress={busy ? undefined : signOutAndroidAccount} />
            </Group>
          </>
        ) : (
          <>
            <View style={{ alignItems: 'center', paddingVertical: 24, gap: 12 }}>
              <Image source={mascot} style={{ width: 76, height: 76, borderRadius: 20 }} />
              <Text accessibilityRole="header" style={{ color: p.text, fontSize: 22, fontWeight: '700', textAlign: 'center' }}>
                マネーちゃんにログイン
              </Text>
              <Text style={{ color: p.textSecondary, textAlign: 'center' }}>GoogleアカウントでAIレシート用のクレジットを確認できます。</Text>
            </View>
            <Group>
              <Row title={busy ? '処理中…' : 'Google で続ける'} chevron={!busy} onPress={busy ? undefined : signInAndroidAccount} />
            </Group>
            <Text style={{ color: p.textSecondary }}>手入力の家計簿はログインせずに使えます。</Text>
          </>
        )}
        {message ? <Text accessibilityLiveRegion="polite" style={{ color: p.textSecondary }}>{message}</Text> : null}
      </Screen>
    </>
  );
}
