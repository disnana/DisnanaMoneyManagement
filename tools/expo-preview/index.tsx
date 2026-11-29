import { useState } from 'react';
import { registerRootComponent } from 'expo';
import { Keyboard, Pressable, Text, View } from 'react-native';
import { SafeAreaProvider, SafeAreaView } from 'react-native-safe-area-context';
import AccountSettings from '@/app/settings/account';
import type { ReceiptDocument } from '@/lib/androidReceiptClient';
import { getReceiptImport } from '@/lib/receiptImport';
import { usePalette } from '@/lib/theme';
import { useThemePref, type ThemePref } from '@/lib/themePref';
import { AndroidKeyboardProvider } from '@/ui/AndroidKeyboardProvider';
import { FormScrollView } from '@/ui/FormScrollView';
import { ReceiptExpenseReview } from '@/ui/ReceiptExpenseReview';
import { Segmented } from '@/ui/kit';
import { closeDraft, usePreviewDraft } from './router';

const pages = [{ id: 'receipt', label: '読み取り結果' }, { id: 'account', label: 'アカウント' }] as const;
type Page = (typeof pages)[number]['id'];
const themes = [
  { id: 'system', label: '端末設定' }, { id: 'light', label: 'ライト' }, { id: 'dark', label: 'ダーク' },
] as const;

const document: ReceiptDocument = {
  source_image_ids: ['g1-p1'], document_type: 'itemized_receipt', status: 'success',
  quality_reason: null, merchant: '食卓マート', date: '2026-11-29', currency: 'JPY',
  subtotal_minor: null, discount_minor: null, tax_minor: null, total_minor: 1427,
  items: [
    { name: '国産鶏むね肉と北海道産野菜の濃厚クリームシチュー', amount_minor: 1298 },
    { name: '有機バナナ', amount_minor: 129 },
  ],
  payments: [],
};

function Preview() {
  const p = usePalette();
  const [page, setPage] = useState<Page>('receipt');
  const [theme, setTheme] = useThemePref();
  const draftId = usePreviewDraft();
  const draft = draftId ? getReceiptImport(draftId) : undefined;

  return <SafeAreaView style={{ flex: 1, backgroundColor: p.bg }}>
    <View style={{ paddingHorizontal: 16, paddingTop: 8, gap: 8 }}>
      <Text accessibilityRole="header" style={{ color: p.text, fontWeight: '700', fontSize: 20 }}>サンプル操作</Text>
      <Segmented<Page> options={[...pages]} value={page} onChange={(next) => {
        Keyboard.dismiss();
        closeDraft();
        setPage(next);
      }} />
      <Segmented<ThemePref> options={[...themes]} value={theme} onChange={setTheme} />
    </View>
    {page === 'account' ? <AccountSettings /> :
      <FormScrollView style={{ flex: 1 }} contentContainerStyle={{ padding: 16, paddingBottom: 32, gap: 12 }}
        automaticallyAdjustKeyboardInsets keyboardShouldPersistTaps="handled" keyboardDismissMode="on-drag">
        {draft ? <View style={{ gap: 12 }}>
          <Text accessibilityRole="header" style={{ color: p.text, fontSize: 18, fontWeight: '700' }}>登録内容の確認</Text>
          <Text style={{ color: p.text }}>{draft.merchant} · ¥{draft.total.toLocaleString('ja-JP')}</Text>
          {draft.entries.map((entry, index) => <Text key={index} style={{ color: p.text }}>
            {entry.title} · ¥{entry.amount.toLocaleString('ja-JP')}
          </Text>)}
          <Pressable onPress={closeDraft} accessibilityRole="button" style={{ minHeight: 48, justifyContent: 'center' }}>
            <Text style={{ color: p.tint }}>読み取り結果に戻る</Text>
          </Pressable>
        </View> : null}
        <View style={{ display: draft ? 'none' : 'flex', gap: 6, padding: 12, borderRadius: 14, backgroundColor: p.fill }}>
          <Text style={{ color: p.textSecondary }}>レシート · 読み取り完了</Text>
          <Text style={{ color: p.text, fontSize: 17, fontWeight: '700' }}>{document.merchant}</Text>
          <Text style={{ color: p.textSecondary }}>{document.date} · 合計 ¥{document.total_minor?.toLocaleString('ja-JP')}</Text>
          <ReceiptExpenseReview document={document} />
        </View>
      </FormScrollView>}
  </SafeAreaView>;
}

registerRootComponent(() => <SafeAreaProvider><AndroidKeyboardProvider><Preview /></AndroidKeyboardProvider></SafeAreaProvider>);
