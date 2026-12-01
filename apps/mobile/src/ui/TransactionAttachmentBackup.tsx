import { useEffect, useRef, useState } from 'react';
import { Text } from 'react-native';
import { File } from 'expo-file-system';
import * as Sharing from 'expo-sharing';
import { usePalette } from '@/lib/theme';
import { AttachmentBackupError } from '@/lib/attachmentBackupFormat';
import {
  discardAttachmentBackup, exportAttachmentBackupPart, prepareAttachmentBackup, restoreAttachmentBackup,
  stageAttachmentBackup, type AttachmentBackupExport, type StagedAttachmentBackup,
} from '@/lib/transactionAttachmentBackup';
import { DeleteDialog } from './DeleteDialog';
import { Group, Row } from './kit';

export function TransactionAttachmentBackup({ transactions }: { transactions: readonly { id: string }[] }) {
  const p = usePalette();
  const mounted = useRef(false);
  const currentTransactions = useRef(transactions);
  currentTransactions.current = transactions;
  const inProgress = useRef(false);
  const pending = useRef<{ backup: StagedAttachmentBackup; transactions: typeof transactions } | undefined>(undefined);
  const [busy, setBusy] = useState(false);
  const [backup, setBackup] = useState<StagedAttachmentBackup>();
  const [preparedExport, setPreparedExport] = useState<{
    plan: AttachmentBackupExport; transactions: typeof transactions;
  }>();
  const [error, setError] = useState('');
  const [message, setMessage] = useState('');

  useEffect(() => {
    mounted.current = true;
    return () => {
      mounted.current = false;
      if (pending.current) discardAttachmentBackup(pending.current.backup);
      pending.current = undefined;
    };
  }, []);

  const removePending = () => {
    if (pending.current) discardAttachmentBackup(pending.current.backup);
    pending.current = undefined;
    if (mounted.current) setBackup(undefined);
  };

  const perform = async (operation: () => Promise<void>) => {
    if (inProgress.current) return;
    inProgress.current = true;
    setBusy(true);
    setError('');
    setMessage('');
    try {
      await operation();
    } catch (failure) {
      if (mounted.current) {
        // Native I/O diagnostics can contain private paths. Show only our own user-facing strings.
        const description = failure instanceof AttachmentBackupError
          ? failure.message : 'ファイルを処理できませんでした。端末に保存したファイルと空き容量を確認してください。';
        setError(description);
      }
    } finally {
      inProgress.current = false;
      if (mounted.current) setBusy(false);
    }
  };

  const shareFile = (file: File) => Sharing.shareAsync(file.uri, {
    mimeType: 'application/octet-stream', dialogTitle: '添付画像バックアップ',
  });

  const exportFile = () => perform(async () => {
    setPreparedExport(undefined);
    if (!await Sharing.isAvailableAsync()) throw new AttachmentBackupError('この端末ではファイルを共有できません。');
    const snapshot = currentTransactions.current;
    const active = () => mounted.current && currentTransactions.current === snapshot;
    const plan = await prepareAttachmentBackup(snapshot, active);
    if (plan.parts.length > 1) {
      if (mounted.current) setPreparedExport({ plan, transactions: snapshot });
      return;
    }
    const count = await exportAttachmentBackupPart(plan, 0, active, shareFile);
    if (mounted.current) setMessage(`添付画像${count}件の共有画面を開きました。`);
  });

  const exportSelection = preparedExport?.transactions === transactions ? preparedExport : undefined;
  const exportPart = (index: number) => perform(async () => {
    if (!exportSelection) return;
    const { plan, transactions: snapshot } = exportSelection;
    await exportAttachmentBackupPart(plan, index, () => mounted.current && currentTransactions.current === snapshot, shareFile);
    if (mounted.current) setMessage(`${index + 1}/${plan.parts.length} の共有画面を開きました。`);
  });

  const choose = () => perform(async () => {
    const selected = await File.pickFileAsync({ mimeTypes: '*/*' });
    if (selected.canceled || !mounted.current) return;
    const snapshot = currentTransactions.current;
    const staged = await stageAttachmentBackup(selected.result, snapshot, () => mounted.current && currentTransactions.current === snapshot);
    if (!mounted.current) {
      discardAttachmentBackup(staged);
      return;
    }
    removePending();
    pending.current = { backup: staged, transactions: snapshot };
    setBackup(staged);
  });

  return <>
    <Group>
      <Row title="添付画像を書き出す" subtitle="画像と取引IDを暗号化せず別ファイルに保存"
        icon={{ ios: 'photo', android: 'photo' }} chevron onPress={busy ? undefined : exportFile} />
      <Row title="添付画像を復元" subtitle="家計を移したときは同じJSONを先に復元"
        icon={{ ios: 'square.and.arrow.down', android: 'file_download' }} chevron onPress={busy ? undefined : choose} />
    </Group>
    {exportSelection ? <Group>
      <Row title={`添付画像のバックアップ（${exportSelection.plan.parts.length}ファイル）`}
        subtitle="すべてのファイルを保存し、復元時は1つずつ選びます。" />
      {exportSelection.plan.parts.map((part, index) => (
        <Row key={index} title={`ファイル ${index + 1}/${exportSelection.plan.parts.length}`}
          subtitle={`添付 ${part.links}件`} icon={{ ios: 'square.and.arrow.up', android: 'upload_file' }}
          chevron onPress={busy ? undefined : () => void exportPart(index)} />
      ))}
    </Group> : null}
    {busy && !backup ? <Text accessibilityLiveRegion="polite" style={{ color: p.textSecondary }}>添付画像を確認中</Text> : null}
    {error && !backup ? <Text accessibilityRole="alert" style={{ color: p.danger }}>{error}</Text> : null}
    {message ? <Text accessibilityLiveRegion="polite" style={{ color: p.text }}>{message}</Text> : null}
    <DeleteDialog visible={!!backup} heading="添付画像を復元しますか？"
      title={backup ? `バックアップ内の添付 ${backup.images.length}件` : undefined}
      description={error || '同じIDの取引に画像を追加します。現在の取引や添付画像は削除されません。'}
      confirmLabel="復元する" onCancel={() => { if (!inProgress.current) { removePending(); setError(''); } }}
      onDelete={() => perform(async () => {
        const selection = pending.current;
        if (!selection) return;
        const result = await restoreAttachmentBackup(selection.backup,
          () => mounted.current && currentTransactions.current === selection.transactions);
        removePending();
        if (mounted.current) setMessage(`添付画像${result.added}枚を復元しました。${result.skipped ? `重複画像${result.skipped}枚は追加していません。` : ''}`);
      })} />
  </>;
}
