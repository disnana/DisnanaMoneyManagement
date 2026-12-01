import { useEffect, useRef, useState } from 'react';
import { ActivityIndicator, Pressable, Text, View } from 'react-native';
import * as DocumentPicker from 'expo-document-picker';
import { Image } from 'expo-image';
import { router, Stack, useLocalSearchParams } from 'expo-router';
import { formatShortDate } from '@dmm/core/utils/format';
import { removeCachedImage } from '@/lib/localImageFiles';
import { useFinance } from '@/lib/store';
import { metrics, usePalette } from '@/lib/theme';
import {
  compressTransactionAttachment, TransactionAttachmentCompressionError, transactionAttachmentSourceLimitMB,
} from '@/lib/transactionAttachmentCompression';
import { readAttachmentCompressionPreferences } from '@/lib/transactionAttachmentCompressionPreferences';
import { stagePickedTransactionImage } from '@/lib/transactionAttachmentPickerCache';
import {
  attachTransactionImage, listTransactionAttachments, removeTransactionAttachment,
  transactionAttachmentLimit, transactionAttachmentsAvailable, type TransactionAttachment,
} from '@/lib/transactionAttachments';
import { DeleteDialog } from '@/ui/DeleteDialog';
import { AttachmentImageViewer } from '@/ui/AttachmentImageViewer';
import { Group, Row, Screen } from '@/ui/kit';

export default function TransactionAttachmentsScreen() {
  const { id } = useLocalSearchParams<{ id?: string }>();
  const { state } = useFinance();
  const p = usePalette();
  const transaction = typeof id === 'string' ? state.transactions.find((row) => row.id === id) : undefined;
  return <>
    <Stack.Screen options={{ title: '添付画像' }} />
    <Screen>
      {transaction && transactionAttachmentsAvailable
        ? <TransactionImages key={transaction.id} id={transaction.id} title={transaction.title} date={transaction.date} />
        : <Text style={{ color: p.textSecondary }}>
          {transactionAttachmentsAvailable ? '取引が見つかりません。' : 'この端末では画像を添付できません。'}
        </Text>}
    </Screen>
  </>;
}

function TransactionImages({ id, title, date }: { id: string; title: string; date: string }) {
  const p = usePalette();
  const visible = useRef(true);
  const picking = useRef(false);
  const [busy, setBusy] = useState(false);
  const [images, setImages] = useState<TransactionAttachment[]>([]);
  const [preview, setPreview] = useState<{ uri: string; label: string }>();
  const [pendingDelete, setPendingDelete] = useState<TransactionAttachment>();
  const [error, setError] = useState('');

  useEffect(() => {
    visible.current = true;
    try {
      setImages(listTransactionAttachments(id));
    } catch {
      setError('添付画像を読み込めませんでした。');
    }
    return () => { visible.current = false; };
  }, [id]);

  const chooseImage = async () => {
    if (picking.current) return;
    picking.current = true;
    setBusy(true);
    setError('');
    let uri: string | undefined;
    let compressed: string | undefined;
    try {
      const result = await DocumentPicker.getDocumentAsync({
        type: ['image/jpeg', 'image/png'], multiple: false, copyToCacheDirectory: false, base64: false,
      });
      if (result.canceled) return;
      const asset = result.assets[0];
      if (!asset || !visible.current) return;
      uri = await stagePickedTransactionImage(asset, () => visible.current);
      if (!uri || !visible.current) return;
      compressed = await compressTransactionAttachment(uri, () => visible.current, readAttachmentCompressionPreferences());
      if (!compressed || !visible.current) return;
      await attachTransactionImage(id, compressed, () => visible.current);
      if (visible.current) setImages(listTransactionAttachments(id));
    } catch (failure) {
      if (visible.current) setError(failure instanceof TransactionAttachmentCompressionError
        ? failure.message
        : `画像を保存できませんでした。JPEGまたはPNGの${transactionAttachmentSourceLimitMB} MB以下の画像を選んでください。`);
    } finally {
      if (compressed) removeCachedImage(compressed);
      if (uri) removeCachedImage(uri);
      picking.current = false;
      if (visible.current) setBusy(false);
    }
  };

  const removeImage = () => {
    if (!pendingDelete) return;
    try {
      removeTransactionAttachment(id, pendingDelete.name);
      setImages(listTransactionAttachments(id));
      setError('');
    } catch {
      setError('画像を削除できませんでした。もう一度お試しください。');
    } finally {
      setPendingDelete(undefined);
    }
  };

  return <>
    <View style={{ gap: 4, paddingHorizontal: 4 }}>
      <Text accessibilityRole="header" style={{ color: p.text, fontSize: 20, fontWeight: '700' }}>{title}</Text>
      <Text style={{ color: p.textSecondary, fontSize: 14 }}>{formatShortDate(date)}</Text>
    </View>
    <Group>
      <Row title="画像を添付" subtitle={`JPEG・PNG · ${transactionAttachmentSourceLimitMB} MB以下`}
        icon={{ ios: 'paperclip', android: 'attach_file' }} chevron={!busy && images.length < transactionAttachmentLimit}
        onPress={!busy && images.length < transactionAttachmentLimit ? () => void chooseImage() : undefined} />
      <Row title="画像の圧縮設定" icon={{ ios: 'slider.horizontal.3', android: 'tune' }} chevron={!busy}
        onPress={!busy ? () => router.push('/settings/attachment-compression') : undefined} />
    </Group>
    {busy ? <ActivityIndicator accessibilityLabel="画像を保存しています" color={p.tint} /> : null}
    <Text style={{ color: p.textSecondary, fontSize: 13, paddingHorizontal: 4 }}>
      端末に保存 · 1取引につき{transactionAttachmentLimit}枚まで
    </Text>
    {error ? <Text accessibilityRole="alert" style={{ color: p.danger, paddingHorizontal: 4 }}>{error}</Text> : null}
    {images.length > 0 ? <Group>
      {images.map((image, index) => <View key={image.name} style={{ padding: 12, gap: 4 }}>
        <Pressable accessibilityRole="button" accessibilityLabel={`添付画像 ${index + 1} を開く`}
          onPress={() => setPreview({ uri: image.uri, label: `添付画像 ${index + 1} / ${images.length}` })}>
          <Image source={{ uri: image.uri }} contentFit="contain" cachePolicy="none"
            style={{ height: 144, backgroundColor: p.fill, borderRadius: metrics.cardRadius }} />
        </Pressable>
        <Row title={`画像 ${index + 1} を削除`}
          icon={{ ios: 'trash', android: 'delete' }} iconColor={p.danger} compact
          onPress={() => setPendingDelete(image)} />
      </View>)}
    </Group> : null}
    <AttachmentImageViewer image={preview} onClose={() => setPreview(undefined)} />
    <DeleteDialog visible={!!pendingDelete} heading="添付画像を削除しますか？"
      onCancel={() => setPendingDelete(undefined)} onDelete={removeImage} />
  </>;
}
