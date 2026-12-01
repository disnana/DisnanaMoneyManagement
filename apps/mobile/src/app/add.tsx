import { useMemo, useRef, useState } from 'react';
import { Alert, Keyboard, Platform, Pressable, StyleSheet, Switch, Text, TextInput, View } from 'react-native';
import { Stack, router, useLocalSearchParams } from 'expo-router';
import { SymbolView, type SymbolViewProps } from 'expo-symbols';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import type { Account, IncomeTaxCategory, Transaction, TransactionScope, TransactionType } from '@dmm/core/types/finance';
import { ACCOUNTING_SUBJECTS, ACCOUNT_TYPE_LABELS, INCOME_TAX_CATEGORY_LABELS, getCategoryById, getOrderedCategories } from '@dmm/core/data/categories';
import { formatJPY, formatMonthLabel, getTodayString } from '@dmm/core/utils/format';
import { getBillingMonthForDate } from '@dmm/core/utils/creditCard';
import { getTransactionLedger } from '@dmm/core/utils/ledgers';
import { ACCOUNT_ICONS } from '@/lib/accountIcons';
import { categoryIcon } from '@/lib/categoryIcons';
import { ledgerColor, ledgerIcon } from '@/lib/ledgerAppearance';
import { useLedgerPicker } from '@/lib/ledgerPicker';
import { useCategoryPicker } from '@/lib/categoryPicker';
import { useAppReducedMotion } from '@/lib/motionPref';
import { useFinance } from '@/lib/store';
import { closeEditor, useFinanceSubmit } from '@/lib/useFinanceSubmit';
import { usePalette, metrics } from '@/lib/theme';
import { pickOne } from '@/lib/pick';
import { receiptExpenseDate, receiptSupported } from '@/lib/receiptDraftFiles';
import { getAndroidAccountSnapshot } from '@/lib/androidAccount';
import type { ReceiptATMDirection } from '@/lib/androidReceiptClient';
import { financeStorage } from '@/lib/financeStorage';
import { clearReceiptImport, getReceiptImport, receiptATMAccounts, RECEIPT_ATM_DIRECTION_LABELS } from '@/lib/receiptImport';
import { listReceiptImageCopies } from '@/lib/receiptImageCopies';
import { attachTransactionImage, hasTransactionAttachmentContent } from '@/lib/transactionAttachments';
import { success, tick } from '@/lib/haptics';
import { KEYBOARD_ACCESSORY_ID } from '@/ui/KeyboardDone';
import { Group, IconBadge, Row, Screen, Segmented } from '@/ui/kit';
import { DeleteDialog } from '@/ui/DeleteDialog';
import { CardHeader, CardSurface } from '@/ui/CardSurface';
import { FormScrollView } from '@/ui/FormScrollView';
import { HeaderAction } from '@/ui/HeaderAction';
import { TransactionDatePicker } from '@/ui/TransactionDatePicker';
import { TransactionInput } from '@/ui/TransactionForm';
import { TransactionTemplates } from '@/ui/TransactionTemplates';
import type { TransactionTemplateFields } from '@/lib/transactionTemplates';

const TYPE_LABELS = { income: '収入', expense: '支出', transfer: '振替' };
const TAX_CATEGORY_GUIDE: Record<IncomeTaxCategory, string> = {
  salary: '勤務先から受け取る給与・賞与',
  business: '事業として営む活動から得た所得',
  miscellaneous: '公的年金など。他の所得区分に当てはまらないもの',
  dividend: '株式の配当や預貯金の利子をまとめて記録',
  temporary: '懸賞の賞金など、対価の性質を持たない一時的な所得',
  non_taxable: '非課税と確認した収入や贈与の記録用',
};

function toDateString(d: Date): string {
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

function dateLabel(date: string): string {
  const d = new Date(`${date}T00:00:00`);
  return `${d.getFullYear()}年${d.getMonth() + 1}月${d.getDate()}日（${['日', '月', '火', '水', '木', '金', '土'][d.getDay()]}）`;
}

export default function AddScreen() {
  const p = usePalette();
  const insets = useSafeAreaInsets();
  const reduceMotion = useAppReducedMotion();
  const pickLedger = useLedgerPicker();
  const pickCategory = useCategoryPicker();
  const params = useLocalSearchParams<{
    id?: string; accountId?: string; toAccountId?: string; billingMonth?: string; amount?: string;
    receiptImportId?: string;
  }>();
  const { id } = params;
  const submit = useFinanceSubmit();
  const lastContinuedAmount = useRef('');
  const { state, visibleState, ledgers, activeLedger, addTransaction, addTransactionsBatch, addTransactionsWithIDs, updateTransaction,
    deleteTransaction, reorderAccounts, showSavedTransaction } = useFinance();
  const accountsById = useMemo(() => new Map(state.accounts.map((a) => [a.id, a])), [state.accounts]);
  const editing = useMemo(() => (id ? state.transactions.find((t) => t.id === id) : undefined), [id, state.transactions]);
  // The Android keyboard provider allows the screen to extend behind the navigation bar.
  const bottomPadding = Platform.OS === 'android' && !editing ? Math.max(28, insets.bottom + 12) : 28;
  const paymentCard = state.accounts.find((a) => a.id === params.toAccountId && a.type === 'credit');
  const paymentMonth = paymentCard && params.billingMonth && /^\d{4}-(0[1-9]|1[0-2])$/.test(params.billingMonth)
    ? params.billingMonth : undefined;
  const transferAccounts = state.accounts.filter((a) => a.type !== 'debit');
  const defaultAccount = state.accounts.find((a) => a.id === params.accountId) ??
    (paymentMonth ? transferAccounts.find((a) => a.type === 'bank') : visibleState.accounts[0] ?? state.accounts[0]);
  const receiptImportId = receiptSupported && !id && !paymentMonth && typeof params.receiptImportId === 'string'
    ? params.receiptImportId : undefined;
  const [receiptDraft] = useState(() => receiptImportId ? getReceiptImport(receiptImportId) : undefined);
  const [receiptCopyAvailable] = useState(() => {
    const images = receiptDraft?.images;
    return Boolean(images && images.accountId === getAndroidAccountSnapshot().accountId &&
      images.pageIDs.length && listReceiptImageCopies(images.accountId, images.jobId, images.pageIDs).length === new Set(images.pageIDs).size);
  });
  const findReceiptImport = () => {
    if (!receiptDraft?.images) return undefined;
    if (receiptDraft.images.accountId !== getAndroidAccountSnapshot().accountId) return null;
    try { return financeStorage.findReceiptImageImport?.(receiptDraft.images.operationKey) ?? (receiptDraft.attachmentOnly ? null : undefined); }
    catch { return null; }
  };
  const [attachCopies, setAttachCopies] = useState(false);
  const [attachmentRetry, setAttachmentRetry] = useState<readonly string[] | null | undefined>(findReceiptImport);
  const [attachmentFailed, setAttachmentFailed] = useState(false);
  const [attaching, setAttaching] = useState(false);
  const attachmentBusy = useRef(false);
  const atmDraft = receiptDraft?.mode === 'atm_transfer' ? receiptDraft : undefined;
  const receiptEntries = receiptDraft?.mode === 'items' ? receiptDraft.entries : undefined;
  const [receiptCategories, setReceiptCategories] = useState<Record<number, string>>({});

  const [type, setType] = useState<TransactionType>(editing?.type ?? (paymentMonth || atmDraft ? 'transfer' : 'expense'));
  const [atmDirection, setATMDirection] = useState<ReceiptATMDirection | ''>('');
  const [amount, setAmount] = useState(editing ? String(editing.amount) : paymentMonth ? params.amount ?? ''
    : receiptDraft?.total != null ? String(receiptDraft.total) : '');
  const [transferFee, setTransferFee] = useState(editing?.transferFee != null ? String(editing.transferFee) : '');
  const [pointUsed, setPointUsed] = useState(editing?.pointUsed ? String(editing.pointUsed) : '');
  const [date, setDate] = useState(editing?.date ?? receiptExpenseDate(receiptDraft?.date ?? undefined) ?? getTodayString());
  const [dateOpen, setDateOpen] = useState(false);
  const [deleteOpen, setDeleteOpen] = useState(false);
  const [categoryId, setCategoryId] = useState(() => editing?.categoryId ??
    getOrderedCategories('expense', state.customCategories, state.categoryOrder?.expense, state.hiddenCategoryIds)[0]?.id ?? '');
  const [accountId, setAccountId] = useState(atmDraft ? '' : editing?.accountId ?? defaultAccount?.id ?? '');
  const [toAccountId, setToAccountId] = useState(atmDraft ? '' : editing?.toAccountId ?? paymentCard?.id ??
    transferAccounts.find((a) => a.id !== defaultAccount?.id)?.id ?? '');
  const [title, setTitle] = useState(editing?.title ?? (paymentMonth && paymentCard
    ? `${paymentCard.name} ${formatMonthLabel(paymentMonth)}の支払い`
    : receiptDraft?.merchant || (atmDraft ? 'ATM振替' : '')));
  const [memo, setMemo] = useState(editing?.memo ?? (receiptDraft?.mode !== 'atm_transfer' ? receiptDraft?.memo : undefined) ?? '');
  const [scope, setScope] = useState<TransactionScope>(editing?.scope ??
    (!paymentMonth && (activeLedger?.kind === 'business' || (!atmDraft && defaultAccount?.usageScope === 'business')) ? 'business' : 'personal'));
  const [ledgerId, setLedgerId] = useState(() => editing
    ? getTransactionLedger(editing, accountsById, ledgers).id
    : paymentMonth ? undefined : activeLedger?.id);
  const [ratio, setRatio] = useState(String(editing?.businessRatio ?? 100));
  const [ratioFocused, setRatioFocused] = useState(false);
  const [subject, setSubject] = useState(editing?.accountingSubject ?? '');
  const [counterparty, setCounterparty] = useState(editing?.counterparty ?? receiptDraft?.merchant ?? '');
  const [taxCat, setTaxCat] = useState<IncomeTaxCategory | undefined>(editing?.incomeTaxCategory);
  const taxSelection = taxCat ?? (scope === 'business' ? 'business' : undefined);
  const [withholding, setWithholding] = useState(editing?.withholdingTax ? String(editing.withholdingTax) : '');
  const [advanceOn, setAdvanceOn] = useState(Boolean(editing?.advance));
  const [advanceFor, setAdvanceFor] = useState(editing?.advance?.for ?? '');
  const isBusiness = scope === 'business' && !advanceOn;
  const businessRatio = Math.min(100, Math.max(0, Math.round(Number(ratio) || 0)));
  const expenseAmount = Number(amount);
  const ledger = getTransactionLedger({ accountId, ledgerId, scope }, accountsById, ledgers);

  const customCategories = state.customCategories;
  const account = state.accounts.find((a) => a.id === accountId);
  const destination = state.accounts.find((a) => a.id === toAccountId);
  const atmSourceAccounts = atmDirection ? receiptATMAccounts(state.accounts, atmDirection, 'source') : [];
  const atmDestinationAccounts = atmDirection ? receiptATMAccounts(state.accounts, atmDirection, 'destination') : [];
  const showTransferFee = type === 'transfer' && (atmDraft ? atmDirection !== '' : editing?.transferFee != null);
  const isCardPayment = type === 'transfer' && destination?.type === 'credit';
  const allowsPoints = (type === 'expense' && !receiptEntries) || isCardPayment;
  const points = allowsPoints ? Number(pointUsed) : 0;
  const validPoints = Number.isSafeInteger(points) && points >= 0 && points <= Number(amount);
  const linkedBank = account?.type === 'debit'
    ? state.accounts.find((a) => a.id === account.linkedBankAccountId && a.type === 'bank') : undefined;
  const targetBillingMonth = type === 'transfer' && destination?.type === 'credit'
    ? (destination.id === editing?.toAccountId ? editing?.targetBillingMonth
      : destination.id === paymentCard?.id ? paymentMonth : undefined)
    : undefined;
  const category = getCategoryById(type === 'transfer' ? 'transfer' : categoryId, customCategories);
  const shiftDate = (days: number) => {
    const next = new Date(`${date}T00:00:00`);
    next.setDate(next.getDate() + days);
    tick();
    setDate(toDateString(next));
  };

  const changeType = (t: TransactionType) => {
    setType(t);
    if (t !== 'transfer') {
      const options = getOrderedCategories(t, customCategories, state.categoryOrder?.[t], state.hiddenCategoryIds);
      if (!options.some((item) => item.id === categoryId)) {
        setCategoryId(options[0]?.id ?? '');
      }
    }
    if (t === 'transfer') {
      const from = transferAccounts.find((a) => a.id === accountId) ?? linkedBank ?? transferAccounts[0];
      const to = transferAccounts.find((a) => a.id === toAccountId && a.id !== from?.id) ??
        transferAccounts.find((a) => a.id !== from?.id);
      setAccountId(from?.id ?? '');
      setToAccountId(to?.id ?? '');
    }
  };

  const pickAccount = async (setter: (v: string) => void, label: string, excludeId?: string) => {
    const choices = atmDraft ? (label === '入金先' ? atmDestinationAccounts : atmSourceAccounts)
      : (type === 'transfer' ? transferAccounts : state.accounts).filter((a) => a.id !== excludeId);
    if (choices.length === 0) {
      Alert.alert('選べる口座がありません', atmDraft ? '口座画面で日本円の銀行口座と現金を登録してください。' : undefined);
      return;
    }
    const currentId = label === '入金先' && type === 'transfer' ? toAccountId : accountId;
    const choice = await pickOne(label, choices.map((a) => ({
      id: a.id,
      label: a.name,
      subtitle: a.institution && !a.name.includes(a.institution) ? a.institution : undefined,
      searchText: ACCOUNT_TYPE_LABELS[a.type],
      icon: ACCOUNT_ICONS[a.type],
      color: a.type === 'bank' || a.type === 'foreign_bank' ? p.income
        : a.type === 'credit' ? '#8167BF' : p.tint,
      selected: a.id === currentId,
    })), {
      layout: 'divided',
      searchLabel: '口座名・金融機関を検索',
      onReorder: (ids) => {
        const included = new Set(ids);
        let next = 0;
        return reorderAccounts(state.accounts.map((account) => included.has(account.id) ? ids[next++] : account.id));
      },
    });
    if (choice) setter(choice);
  };

  const attachReceiptCopies = async (transactionIDs: readonly string[]) => {
    const images = receiptDraft?.images;
    if (!images || attachmentBusy.current) return false;
    attachmentBusy.current = true;
    setAttaching(true);
    const ownsCopies = () => getAndroidAccountSnapshot().accountId === images.accountId;
    try {
      if (!ownsCopies()) return false;
      const copies = listReceiptImageCopies(images.accountId, images.jobId, images.pageIDs);
      if (!copies.length || copies.length !== new Set(images.pageIDs).size) return false;
      for (const transactionId of transactionIDs) {
        for (const { uri } of copies) {
          if (!ownsCopies()) return false;
          const linked = await attachTransactionImage(transactionId, uri, ownsCopies);
          if (!linked && !(await hasTransactionAttachmentContent(transactionId, uri))) return false;
        }
      }
      return true;
    } catch {
      return false;
    } finally {
      attachmentBusy.current = false;
      setAttaching(false);
    }
  };

  const save = async (keepOpen: boolean) => {
    if (attachmentRetry !== undefined || receiptDraft?.attachmentOnly) return;
    if (amount && lastContinuedAmount.current === amount) return;
    if (receiptImportId && (!receiptDraft || getReceiptImport(receiptImportId) !== receiptDraft ||
      (receiptDraft.images && receiptDraft.images.accountId !== getAndroidAccountSnapshot().accountId))) {
      Alert.alert('レシートの結果を開き直してください');
      return;
    }
    if (id && !editing) {
      Alert.alert('取引が見つかりません');
      return;
    }
    if (atmDraft && !atmDirection) {
      Alert.alert('引き出し・預け入れを選んでください');
      return;
    }
    if (type !== 'transfer' && !categoryId) {
      Alert.alert('カテゴリを選んでください');
      return;
    }
    const value = expenseAmount;
    if (!Number.isSafeInteger(value) || value <= 0) {
      Alert.alert('金額を入力してください');
      return;
    }
    if (!validPoints) {
      Alert.alert('ポイント充当額は合計金額以下で入力してください');
      return;
    }
    const fee = showTransferFee ? Number(transferFee) : 0;
    if (!Number.isSafeInteger(fee) || fee < 0 || (showTransferFee && !Number.isSafeInteger(value + fee))) {
      Alert.alert('手数料を確認してください');
      return;
    }
    if (atmDraft && (!atmSourceAccounts.some((choice) => choice.id === accountId) ||
      !atmDestinationAccounts.some((choice) => choice.id === toAccountId))) {
      Alert.alert('出金元と入金先を選んでください');
      return;
    }
    if (!account || (type === 'transfer' && (!destination || destination.id === account.id ||
      account.type === 'debit' || destination.type === 'debit'))) {
      Alert.alert('口座を確認してください');
      return;
    }
    if (account.type === 'debit' && !linkedBank) {
      Alert.alert('デビットカードの引落口座を設定してください');
      return;
    }
    const payload: Omit<Transaction, 'id'> = {
      type,
      amount: value,
      pointUsed: points || undefined,
      date,
      categoryId: type === 'transfer' ? 'transfer' : categoryId,
      accountId,
      ledgerId: ledger.id,
      toAccountId: type === 'transfer' ? toAccountId : undefined,
      transferFee: fee || undefined,
      targetBillingMonth,
      isPrepayment: targetBillingMonth && paymentMonth
        ? targetBillingMonth > date.slice(0, 7)
        : type === 'transfer' && destination?.type === 'credit' && destination.id === editing?.toAccountId
          ? editing?.isPrepayment : undefined,
      title: title.trim() || (type === 'transfer' ? '口座振替' : category.name),
      memo: memo.trim() || undefined,
      scope: advanceOn ? 'personal' : scope,
      businessRatio: isBusiness && type === 'expense'
        ? businessRatio : undefined,
      accountingSubject: isBusiness && type === 'expense'
        ? subject || category.defaultAccountingSubject : undefined,
      counterparty: counterparty.trim() || undefined,
      incomeTaxCategory: type === 'income' ? taxSelection : undefined,
      withholdingTax: type === 'income' ? Math.round(Number(withholding)) || undefined : undefined,
      advance:
        type === 'expense' && advanceOn
          ? { ...(editing?.advance ?? {}), for: advanceFor.trim() || '未設定' }
          : undefined,
    };
    const continuing = keepOpen && !editing && !receiptDraft;
    let needsAttachmentRetry = false;
    const saved = await submit(async () => {
      const batch = receiptEntries?.map((item, index) => {
        const itemCategoryId = receiptCategories[index] ?? categoryId;
        return {
          ...payload, title: item.title, amount: item.amount, categoryId: itemCategoryId,
          accountingSubject: isBusiness
            ? subject || getCategoryById(itemCategoryId, customCategories).defaultAccountingSubject : undefined,
        };
      });
      if (receiptCopyAvailable && receiptDraft?.images) {
        const created = await addTransactionsWithIDs(batch ?? [payload], receiptDraft.images.operationKey);
        if (!created) return false;
        if (receiptImportId) clearReceiptImport(receiptImportId);
        needsAttachmentRetry = attachCopies && !(await attachReceiptCopies(created));
        if (needsAttachmentRetry) {
          setAttachmentFailed(true);
          setAttachmentRetry(created);
        }
        return true;
      }
      const result = batch ? await addTransactionsBatch(batch) : editing ? await updateTransaction(editing.id, payload) : await addTransaction(payload);
      if (result && receiptImportId) clearReceiptImport(receiptImportId);
      return result;
    }, continuing ? 'stay' : 'leave');
    if (!saved) return;
    showSavedTransaction(date, type, ledger.id);
    success();
    if (needsAttachmentRetry) return;
    if (continuing) {
      lastContinuedAmount.current = amount;
      setAmount((current) => current === amount ? '' : current);
      setPointUsed((current) => current === pointUsed ? '' : current);
      setTitle((current) => current === title ? '' : current);
      setMemo((current) => current === memo ? '' : current);
      return;
    }
    if (receiptDraft) router.dismissTo('/transactions');
    else closeEditor('/transactions');
  };

  const applyTemplate = (fields: TransactionTemplateFields) => {
    const { type, accountId, toAccountId, ledgerId, categoryId } = fields;
    const from = accountsById.get(accountId);
    const destination = accountsById.get(toAccountId);
    const validFrom = from && (type === 'transfer' ? from.type !== 'debit' :
      from.type !== 'debit' || accountsById.get(from.linkedBankAccountId ?? '')?.type === 'bank');
    const validDestination = type === 'transfer' && destination && destination.type !== 'debit' && toAccountId !== accountId;
    const categoryChoices = type === 'transfer' ? [] : getOrderedCategories(type, customCategories, state.categoryOrder?.[type], state.hiddenCategoryIds);
    const validCategory = categoryChoices.some((item) => item.id === categoryId);
    const validLedger = ledgers.some((item) => item.id === ledgerId);

    lastContinuedAmount.current = '';
    setType(type);
    setAmount(fields.amount);
    setPointUsed(fields.pointUsed);
    setCategoryId(validCategory ? categoryId : '');
    setAccountId(validFrom ? accountId : '');
    setToAccountId(validDestination ? toAccountId : '');
    setTitle(fields.title);
    setMemo(fields.memo);
    setScope(fields.scope);
    setLedgerId(validLedger ? ledgerId : undefined);
    setRatio(fields.businessRatio);
    setSubject(fields.accountingSubject);
    setCounterparty(fields.counterparty);
    setTaxCat(fields.incomeTaxCategory);
    setWithholding(fields.withholding);
    setAdvanceOn(fields.advanceFor !== undefined);
    setAdvanceFor(fields.advanceFor ?? '');

    if ((accountId && !validFrom) || (toAccountId && !validDestination) || (categoryId && !validCategory) ||
      (ledgerId && !validLedger)) {
      Alert.alert('登録先を確認してください', 'このテンプレートで使われていた口座、カテゴリ、家計グループのいずれかが変更されています。');
    }
  };

  const fieldRow = (
    label: string,
    value: string,
    onPress: () => void,
    badge?: { name: SymbolViewProps['name']; color: string },
    detail?: string
  ) => (
    <Pressable
      accessibilityRole="button"
      onPress={() => {
        Keyboard.dismiss();
        tick();
        onPress();
      }}
      android_ripple={reduceMotion ? undefined : { color: p.fill }}
      style={({ pressed }) => ({ minHeight: metrics.rowMinHeight, paddingHorizontal: 14, paddingVertical: 8,
        flexDirection: 'row', alignItems: 'center', gap: 10,
        backgroundColor: reduceMotion && pressed ? p.fill : 'transparent' })}>
      <Text style={{ color: p.textSecondary, fontSize: 14, flexBasis: '31%' }}>{label}</Text>
      {badge ? <IconBadge name={badge.name} color={badge.color} size={36} /> : null}
      <View style={{ flex: 1, gap: 2 }}>
        <Text style={{ color: p.text, fontSize: 16, fontWeight: '600' }}>{value}</Text>
        {detail ? <Text style={{ color: p.textSecondary, fontSize: 12 }}>{detail}</Text> : null}
      </View>
      <SymbolView name={{ ios: 'chevron.up.chevron.down', android: 'unfold_more' }} size={13} tintColor={p.textSecondary} />
    </Pressable>
  );

  const accountRow = (label: string, selected: Account | undefined, setter: (value: string) => void, excludeId?: string) =>
    fieldRow(label, selected?.name ?? '選択', () => pickAccount(setter, label, excludeId),
      selected ? { name: ACCOUNT_ICONS[selected.type], color: p.tint } : undefined,
      selected ? ACCOUNT_TYPE_LABELS[selected.type] : undefined);

  const dateStep = (days: number, label: string, name: SymbolViewProps['name']) => (
    <Pressable accessibilityRole="button" accessibilityLabel={label} onPress={() => shiftDate(days)}
      style={{ width: 48, height: 48, alignItems: 'center', justifyContent: 'center' }}>
      <SymbolView name={name} size={17} tintColor={p.tint} />
    </Pressable>
  );

  if (attachmentRetry !== undefined) {
    const registered = attachmentRetry && new Set(state.transactions.map(({ id }) => id));
    const retryIDs = attachmentRetry?.filter((id) => registered?.has(id));
    return <>
      <Stack.Screen options={{ title: '画像の添付' }} />
      <Screen>
        <Text accessibilityRole="alert" style={{ color: p.text }}>{attachmentRetry === null
          ? '取引の登録状況を確認できませんでした。'
          : attachmentFailed ? '取引は登録済みです。画像をすべて添付できませんでした。'
            : retryIDs?.length ? 'この書類の取引は登録済みです。' : 'この書類の登録先の取引は削除されています。'}</Text>
        {!receiptCopyAvailable && retryIDs?.length ?
          <Text style={{ color: p.textSecondary }}>送信画像の控えが揃っていないため、ここでは添付できません。</Text> : null}
        <Group>
          {attachmentRetry === null ? <Row title="登録状況を再確認" onPress={() => setAttachmentRetry(findReceiptImport())} /> : null}
          {receiptCopyAvailable && retryIDs?.length ? <Row title="画像の添付を再試行" onPress={attaching ? undefined : async () => {
            if (await attachReceiptCopies(retryIDs)) router.dismissTo('/transactions');
            else Alert.alert('画像を添付できませんでした', '取引は登録済みです。端末の空き容量とログイン状態を確認してください。');
          }} /> : null}
          <Row title="取引履歴に戻る" onPress={attaching ? undefined : () => router.dismissTo('/transactions')} />
        </Group>
      </Screen>
    </>;
  }

  const headerActions = () => (
    <View style={{ flexDirection: 'row', gap: 6 }}>
      {editing ? (
        <HeaderAction name={{ ios: 'trash', android: 'delete' }} label="取引を削除" circular
          onPress={() => {
            Keyboard.dismiss();
            setDeleteOpen(true);
          }} />
      ) : null}
      <HeaderAction name={{ ios: 'checkmark', android: 'check' }}
        label={editing ? '取引を保存' : receiptEntries ? `${receiptEntries.length}件を登録` : '取引を登録'}
        accent circular onPress={() => save(false)} />
    </View>
  );

  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <Stack.Screen
        options={{
          title: atmDraft ? 'ATM振替を確認' : receiptEntries ? '商品ごとの支出を確認'
            : editing ? `${TYPE_LABELS[type]}を編集` : `${TYPE_LABELS[type]}を記録`,
          ...(Platform.OS === 'ios' ? {
            unstable_headerRightItems: () => [{
              type: 'custom', element: headerActions(), hidesSharedBackground: true,
            }],
          } : { headerRight: headerActions }),
        }}
      />

      <FormScrollView
        style={{ flex: 1 }}
        keyboardShouldPersistTaps="handled"
        keyboardDismissMode="on-drag"
        automaticallyAdjustKeyboardInsets
        contentInsetAdjustmentBehavior="automatic"
        contentContainerStyle={{ flexGrow: 1, padding: 16, gap: 16, paddingBottom: bottomPadding }}>
        {!paymentMonth && !receiptDraft ? <Segmented<TransactionType>
          value={type}
          onChange={changeType}
          options={[
            { id: 'income', label: '収入' },
            { id: 'expense', label: '支出' },
            { id: 'transfer', label: '振替' },
          ]}
        /> : null}

        {atmDraft ? <Group><View style={{ padding: 14, gap: 8 }}>
          <Text style={{ color: p.text, fontSize: 16, fontWeight: '700' }}>ATMの取引</Text>
          <Text style={{ color: p.textSecondary, fontSize: 14 }}>
            {atmDraft.direction ? `読み取り結果は${RECEIPT_ATM_DIRECTION_LABELS[atmDraft.direction]}です。明細を確認して選んでください。`
              : '明細を確認して、取引の種類を選んでください。'}
          </Text>
          <Segmented<ReceiptATMDirection | ''> value={atmDirection}
            onChange={(direction) => {
              if (direction === atmDirection) return;
              setATMDirection(direction);
              setAccountId('');
              setToAccountId('');
              setTransferFee('');
            }}
            options={[
              { id: 'withdrawal', label: RECEIPT_ATM_DIRECTION_LABELS.withdrawal },
              { id: 'deposit', label: RECEIPT_ATM_DIRECTION_LABELS.deposit },
            ]} />
        </View></Group> : null}

        {receiptCopyAvailable ? <Group>
          <View style={{ padding: 14, flexDirection: 'row', alignItems: 'center', gap: 8 }}>
            <Text style={{ color: p.text, flex: 1 }}>確認した画像を取引に添付する</Text>
            <Switch accessibilityLabel="確認した画像を取引に添付する" value={attachCopies} onValueChange={setAttachCopies} />
          </View>
        </Group> : null}
        {!id && !paymentMonth && !receiptImportId && !receiptDraft ? <TransactionTemplates
          name={title.trim() || (type === 'transfer' ? '口座振替' : category.name)}
          fields={{
            type, amount, categoryId: type === 'transfer' ? '' : categoryId, accountId,
            toAccountId: type === 'transfer' ? toAccountId : '', title, memo, scope, ledgerId: ledger.id,
            pointUsed: allowsPoints ? pointUsed : '',
            businessRatio: isBusiness && type === 'expense' ? ratio : '100',
            accountingSubject: isBusiness && type === 'expense' ? subject : '',
            counterparty: type !== 'transfer' ? counterparty : '',
            incomeTaxCategory: type === 'income' ? taxCat : undefined, withholding: type === 'income' ? withholding : '',
            advanceFor: type === 'expense' && advanceOn ? advanceFor : undefined,
          }}
          onApply={applyTemplate} /> : null}

        <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', backgroundColor: p.card, borderRadius: metrics.cardRadius }}>
          {dateStep(-1, '前の日', { ios: 'chevron.left', android: 'chevron_left' })}
          <Pressable accessibilityRole="button" accessibilityLabel={`取引日 ${dateLabel(date)}`}
            style={{ flex: 1, minHeight: 44, flexDirection: 'row', alignItems: 'center', justifyContent: 'center', gap: 6 }}
            onPress={() => { Keyboard.dismiss(); tick(); setDateOpen(true); }}>
            <Text numberOfLines={1} adjustsFontSizeToFit style={{ color: p.tint, fontSize: 16, fontWeight: '600' }}>{dateLabel(date)}</Text>
            <SymbolView name={{ ios: 'chevron.down', android: 'expand_more' }} size={12} tintColor={p.tint} />
          </Pressable>
          {dateStep(1, '次の日', { ios: 'chevron.right', android: 'chevron_right' })}
        </View>
        <Group>
          {type !== 'transfer' ? fieldRow(receiptEntries ? '共通カテゴリ' : 'カテゴリ', categoryId ? category.name : '選択',
            () => pickCategory(type, categoryId, setCategoryId),
            { name: categoryIcon(category.icon ?? category.id), color: category.color }) : null}
          {(!atmDraft || atmDirection) ? accountRow(type === 'transfer' ? '出金元' : type === 'income' ? '入金先' : '支払い方法',
            account, setAccountId, type === 'transfer' ? toAccountId : undefined) : null}
          {type === 'transfer' && (!atmDraft || atmDirection) ? accountRow('入金先', destination, setToAccountId, accountId) : null}
          {fieldRow('家計グループ', ledger.name, async () => {
            const choice = await pickLedger(ledger.id);
            const group = ledgers.find((item) => item.id === choice);
            if (group) {
              setLedgerId(group.id);
              setScope(group.kind === 'business' ? 'business' : 'personal');
            }
          }, { name: ledgerIcon(ledger), color: ledgerColor(ledger) ?? p.tint })}
          {type === 'expense' && (account?.type === 'credit' || account?.type === 'debit') ? (
            <Text style={{ color: p.textSecondary, fontSize: 13, paddingHorizontal: 16, paddingVertical: 10 }}>
              {account.type === 'credit'
                ? `${formatMonthLabel(getBillingMonthForDate(date, account.closingDay, account.paymentMonthOffset))}の請求分`
                : linkedBank ? `${linkedBank.name}から即時引き落とし` : '引落口座を設定してください'}
            </Text>
          ) : null}
          {targetBillingMonth ? (
            <Text style={{ color: p.textSecondary, fontSize: 13, paddingHorizontal: 16, paddingVertical: 10 }}>
              {formatMonthLabel(targetBillingMonth)}の請求への支払い
            </Text>
          ) : null}
        </Group>

        {receiptEntries ? <Group>
          <Text style={{ color: p.text, fontWeight: '700', padding: 16 }}>
            {receiptEntries.length}件 · 合計 {formatJPY(expenseAmount)}
          </Text>
          {receiptEntries.map((item, index) => {
            const itemCategoryId = receiptCategories[index] ?? categoryId;
            return (
              <View key={index}>
                {fieldRow(item.title, formatJPY(item.amount), () => pickCategory('expense', itemCategoryId, (choice) => {
                  setReceiptCategories((current) => ({ ...current, [index]: choice }));
                }), undefined, getCategoryById(itemCategoryId, customCategories).name)}
              </View>
            );
          })}
        </Group> : null}
        <Group>
          {!receiptEntries ? <TransactionInput label={atmDraft ? '入金先に入る金額' : isCardPayment ? 'カードへの支払総額' : '金額'}
            icon={{ ios: 'yensign', android: 'currency_yen' }} accessibilityHint="円単位で入力" value={amount}
            onChangeText={(value) => {
              lastContinuedAmount.current = '';
              setAmount((atmDraft ? value.normalize('NFKC') : value).replace(/[^0-9]/g, ''));
            }}
            keyboardType="number-pad" inputAccessoryViewID={KEYBOARD_ACCESSORY_ID}
            style={{ minHeight: 34, color: type === 'income' ? p.income : p.text,
              fontSize: 28, fontWeight: '700', fontVariant: ['tabular-nums'] }} /> : null}
          {showTransferFee ? <>
            <TransactionInput label="出金元が負担した手数料" optional unit="円" value={transferFee} placeholder="0"
              icon={{ ios: 'yensign', android: 'currency_yen' }} accessibilityHint="出金元から追加で差し引く金額"
              onChangeText={(value) => setTransferFee(value.normalize('NFKC').replace(/[^0-9]/g, ''))}
              keyboardType="number-pad" inputAccessoryViewID={KEYBOARD_ACCESSORY_ID} />
            {atmDraft?.fee != null ? <Text style={{ color: p.textSecondary, fontSize: 13, paddingHorizontal: 16, paddingVertical: 9 }}>
              明細の手数料は{formatJPY(atmDraft.fee)}です。出金元が負担した場合だけ入力してください。
            </Text> : null}
          </> : null}
          {allowsPoints ? (
            <TransactionInput label="うちポイント充当" icon={{ ios: 'star.circle', android: 'stars' }} optional unit="円"
              accessibilityHint="使ったポイントの円換算額" value={pointUsed} placeholder="0"
              onChangeText={(value) => setPointUsed(value.normalize('NFKC').replace(/[^0-9]/g, ''))}
              keyboardType="number-pad" inputAccessoryViewID={KEYBOARD_ACCESSORY_ID} />
          ) : null}
          {points > 0 ? (
            <Text accessibilityLiveRegion="polite" style={{ color: validPoints ? p.textSecondary : p.danger,
              fontSize: 13, paddingHorizontal: 16, paddingVertical: 9 }}>
              {validPoints
                ? `${isCardPayment ? '口座からの出金額' : '実支払額'} ${formatJPY(Number(amount) - points)}`
                : 'ポイント充当額は合計金額以下で入力してください'}
            </Text>
          ) : null}
          {!receiptEntries ? <TransactionInput label="取引内容" icon={{ ios: 'text.alignleft', android: 'subject' }} optional
            value={title} onChangeText={setTitle} placeholder="取引の名前" /> : null}
          <TransactionInput label="メモ" icon={{ ios: 'note.text', android: 'notes' }} optional
            value={memo} onChangeText={setMemo} placeholder="補足があれば入力" />
        </Group>

        {type !== 'transfer' ? (
          <Group>
            <View style={{ padding: 8 }}>
              <Segmented<TransactionScope>
                prominent
                value={scope}
                onChange={setScope}
                options={[
                  { id: 'personal', label: '個人' },
                  { id: 'business', label: '事業' },
                ]}
              />
            </View>
            {type === 'income' ? (
              <>
                <Pressable accessibilityRole="button"
                  accessibilityLabel={`所得区分 ${taxSelection ? INCOME_TAX_CATEGORY_LABELS[taxSelection] : '未設定'}`}
                  onPress={async () => {
                    const entries = Object.entries(INCOME_TAX_CATEGORY_LABELS) as [IncomeTaxCategory, string][];
                    tick();
                    const choice = await pickOne('所得区分', entries.map(([id, label]) => ({
                      id, label, subtitle: TAX_CATEGORY_GUIDE[id], selected: id === taxSelection,
                    })), { description: '税務集計に使う区分です。副業の所得区分などは、収入の実態に応じて確認してください。' });
                    if (choice) setTaxCat(choice as IncomeTaxCategory);
                  }}
                  style={({ pressed }) => ({
                    marginHorizontal: 12, marginVertical: 8, padding: 10, gap: 4, borderWidth: 1,
                    borderColor: p.tint, borderRadius: metrics.controlRadius, backgroundColor: pressed ? p.fill : p.card,
                  })}>
                  <View style={{ flexDirection: 'row', alignItems: 'center', gap: 8 }}>
                    <Text style={{ color: p.textSecondary, fontSize: 14, flexBasis: '30%' }}>所得区分</Text>
                    <Text style={{ flex: 1, color: p.text, fontSize: 16, fontWeight: '600' }}>
                      {taxSelection ? INCOME_TAX_CATEGORY_LABELS[taxSelection] : '選択する'}
                    </Text>
                    <SymbolView name={{ ios: 'chevron.down', android: 'expand_more' }} size={14} tintColor={p.tint} />
                  </View>
                  <Text style={{ color: p.textSecondary, fontSize: 12, lineHeight: 17 }}>
                    {taxSelection ? TAX_CATEGORY_GUIDE[taxSelection] : '税務集計に使う区分を選べます'}
                  </Text>
                </Pressable>
                <TransactionInput label="源泉徴収税額" icon={{ ios: 'doc.plaintext', android: 'description' }} optional unit="円"
                  value={withholding} onChangeText={(value) => setWithholding(value.replace(/[^0-9]/g, ''))}
                  placeholder="明細に記載の税額" keyboardType="number-pad" inputAccessoryViewID={KEYBOARD_ACCESSORY_ID} />
              </>
            ) : null}
            {scope === 'business' && !(isBusiness && type === 'expense') ? (
              <TransactionInput label="取引先" icon={{ ios: 'person.crop.rectangle', android: 'badge' }} optional
                value={counterparty} onChangeText={setCounterparty} placeholder="会社名など" />
            ) : null}
          </Group>
        ) : null}

        {isBusiness && type === 'expense' ? (
          <CardSurface>
            <CardHeader style={{ paddingHorizontal: 14, paddingVertical: 10 }}>
              <Text accessibilityRole="header" style={{ color: p.text, fontSize: 15, fontWeight: '700' }}>経費の内訳</Text>
            </CardHeader>
            {fieldRow('勘定科目', subject || category.defaultAccountingSubject || '選択する', async () => {
              const choice = await pickOne('勘定科目', ACCOUNTING_SUBJECTS.map((name) => ({
                id: name, label: name, selected: name === (subject || category.defaultAccountingSubject),
              })), { layout: 'divided' });
              if (choice) setSubject(choice);
            })}
            <View style={{ borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: p.outline, padding: 14, gap: 12 }}>
              <View style={{ flexDirection: 'row', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 }}>
                <View style={{ flex: 1, minWidth: 125, gap: 3 }}>
                  <Text style={{ color: p.text, fontSize: 14, fontWeight: '600' }}>事業で使った割合</Text>
                  <Text style={{ color: p.textSecondary, fontSize: 12 }}>0〜100%</Text>
                </View>
                <View style={{ minWidth: 108, flexDirection: 'row', gap: 6, alignItems: 'center', paddingHorizontal: 10,
                  borderRadius: 8, borderWidth: 1, borderColor: ratioFocused ? p.tint : p.outline, backgroundColor: p.fill }}>
                  <SymbolView name={{ ios: 'chart.pie', android: 'pie_chart' }} size={16} tintColor={p.textSecondary} />
                  <TextInput accessibilityLabel="事業で使った割合" accessibilityHint="0から100まで入力" value={ratio}
                    onFocus={() => setRatioFocused(true)} onBlur={() => setRatioFocused(false)} onChangeText={(value) => {
                      const digits = value.normalize('NFKC').replace(/[^0-9]/g, '');
                      setRatio(digits ? String(Math.min(100, Number(digits))) : '');
                    }} keyboardType="number-pad" inputAccessoryViewID={KEYBOARD_ACCESSORY_ID} underlineColorAndroid="transparent"
                    style={{ width: 50, minHeight: 46, padding: 0, color: p.text, textAlign: 'right',
                      fontSize: 19, fontWeight: '700', fontVariant: ['tabular-nums'] }} />
                  <Text style={{ color: p.textSecondary, fontSize: 14 }}>%</Text>
                </View>
              </View>
              <View style={{ flexDirection: 'row', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap',
                gap: 8, paddingTop: 11, borderTopColor: p.separator === 'transparent' ? p.outline : p.separator,
                borderTopWidth: StyleSheet.hairlineWidth }}>
                <View style={{ flexShrink: 1, gap: 3 }}>
                  <Text style={{ color: p.textSecondary, fontSize: 13 }}>経費算入額</Text>
                  {Number.isSafeInteger(expenseAmount) && expenseAmount > 0 ? (
                    <Text style={{ color: p.textSecondary, fontSize: 12 }}>{formatJPY(expenseAmount)} × {businessRatio}%</Text>
                  ) : null}
                </View>
                <Text accessibilityLiveRegion="polite" style={{ color: p.text, fontSize: 16, fontWeight: '700', fontVariant: ['tabular-nums'] }}>
                  {Number.isSafeInteger(expenseAmount) && expenseAmount > 0
                    ? formatJPY(Math.round(expenseAmount * (businessRatio / 100))) : '—'}
                </Text>
              </View>
            </View>
            <View style={{ borderTopWidth: StyleSheet.hairlineWidth, borderTopColor: p.outline }}>
              <TransactionInput label="取引先" icon={{ ios: 'person.crop.rectangle', android: 'badge' }} optional
                value={counterparty} onChangeText={setCounterparty} placeholder="会社名など" />
            </View>
          </CardSurface>
        ) : null}

        {type === 'expense' ? (
          <Group>
            <Pressable accessibilityRole="switch" accessibilityLabel="立て替え（あとで回収）"
              accessibilityState={{ checked: advanceOn }} onPress={() => { tick(); setAdvanceOn((value) => !value); }}
              style={{ minHeight: metrics.rowMinHeight, flexDirection: 'row', alignItems: 'center', gap: 12, paddingHorizontal: 16, paddingVertical: 8 }}>
              <Text style={{ flex: 1, color: p.text, fontSize: 16 }}>立て替え（あとで回収）</Text>
              <View style={{ width: 48, height: 28, borderRadius: 14, padding: 3, justifyContent: 'center',
                alignItems: advanceOn ? 'flex-end' : 'flex-start', backgroundColor: advanceOn ? p.tint : p.fill }}>
                <View style={{ width: 22, height: 22, borderRadius: 11, backgroundColor: advanceOn ? p.onTint : p.card,
                  borderWidth: advanceOn ? 0 : 1, borderColor: p.separator }} />
              </View>
            </Pressable>
            {advanceOn ? (
              <TransactionInput label="立て替えた相手" icon={{ ios: 'person', android: 'person' }} optional
                value={advanceFor} onChangeText={setAdvanceFor} placeholder="例：田中さん" />
            ) : null}
          </Group>
        ) : null}

        {!editing ? <View style={{ flexDirection: 'row', gap: 12, marginTop: 'auto', paddingTop: 4 }}>
          <Pressable
            accessibilityRole="button"
            onPress={() => save(false)}
            style={({ pressed }) => ({
              flex: 1, minHeight: 52, borderRadius: 16, backgroundColor: p.tint,
              alignItems: 'center', justifyContent: 'center', opacity: pressed ? 0.8 : 1,
            })}>
            <Text style={{ color: p.onTint, fontSize: 16, fontWeight: '700' }}>
              {receiptEntries ? `${receiptEntries.length}件を登録` : '登録'}
            </Text>
          </Pressable>
          {!paymentMonth && !receiptDraft ? (
            <Pressable
              accessibilityRole="button"
              onPress={() => save(true)}
              style={({ pressed }) => ({
                flex: 1, minHeight: 52, borderRadius: 16, borderWidth: 1, borderColor: p.tint, backgroundColor: p.card,
                alignItems: 'center', justifyContent: 'center', opacity: pressed ? 0.8 : 1,
              })}>
              <Text style={{ color: p.tint, fontSize: 16, fontWeight: '700' }}>続けて登録</Text>
            </Pressable>
          ) : null}
        </View> : null}
      </FormScrollView>

      {dateOpen ? <TransactionDatePicker date={date} onCancel={() => setDateOpen(false)} onPick={(value) => {
        setDate(value);
        setDateOpen(false);
      }} /> : null}
      <DeleteDialog heading="取引を削除しますか？" title={editing?.title} visible={deleteOpen}
        onCancel={() => setDeleteOpen(false)} onDelete={async () => {
          if (!editing || !await submit(() => deleteTransaction(editing.id))) return;
          setDeleteOpen(false);
          success();
          closeEditor('/transactions');
        }} />
    </View>
  );
}
