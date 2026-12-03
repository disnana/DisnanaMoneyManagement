import { useCallback, useRef, useState } from 'react';
import { ActivityIndicator, Modal, Pressable, Text, View } from 'react-native';
import { pickTransactionImage } from '@/lib/pickTransactionImage';
import { Image } from 'expo-image';
import { useFocusEffect } from 'expo-router';
import { SafeAreaView } from 'react-native-safe-area-context';
import { removeCachedImage } from '@/lib/localImageFiles';
import { metrics, usePalette } from '@/lib/theme';
import {
  attachTransactionImage, listTransactionAttachments, removeTransactionAttachment,
  transactionAttachmentLimit, type TransactionAttachment,
} from '@/lib/transactionAttachments';
import { DeleteDialog } from '@/ui/DeleteDialog';
import { Group, Row } from '@/ui/kit';

export function TransactionImages({ id, compact = false }: { id: string; compact?: boolean }) {
  const p = usePalette();
  const visible = useRef(true);
  const picking = useRef(false);
  const [busy, setBusy] = useState(false);
  const [images, setImages] = useState<TransactionAttachment[]>([]);
  const [preview, setPreview] = useState<TransactionAttachment>();
  const [pendingDelete, setPendingDelete] = useState<TransactionAttachment>();
  const [error, setError] = useState('');
  const [previewError, setPreviewError] = useState(false);

  useFocusEffect(useCallback(() => {
    visible.current = true;
    try {
      setImages(listTransactionAttachments(id));
    } catch {
      setError('添付画像を読み込めませんでした。');
    }
    return () => { visible.current = false; };
  }, [id]));

  const chooseImage = async () => {
    if (picking.current) return;
    picking.current = true;
    setBusy(true);
    setError('');
    let uri: string | undefined;
    try {
      uri = (await pickTransactionImage())?.uri;
      if (!uri || !visible.current) return;
      if (await attachTransactionImage(id, uri, () => visible.current) && visible.current) {
        setImages(listTransactionAttachments(id));
      }
    } catch (error) {
      if (visible.current) setError(error instanceof Error ? error.message : '画像を保存できませんでした。');
    } finally {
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
    {images.length > 0 ? (
      <Group>
        <View style={compact ? { flexDirection: 'row', flexWrap: 'wrap', padding: 12, gap: 8 } : undefined}>
          {images.map((image, index) => (
            <View key={image.name} style={compact ? { flexBasis: '47%', flexGrow: 1, maxWidth: '50%' } : { padding: 12, gap: 4 }}>
              <Pressable accessibilityRole="button" accessibilityLabel={`添付画像 ${index + 1} を開く`}
                onPress={() => { setPreviewError(false); setPreview(image); }}>
                <Image source={{ uri: image.uri }} contentFit={compact ? 'cover' : 'contain'}
                  style={{ height: compact ? 96 : 144, backgroundColor: p.fill, borderRadius: metrics.cardRadius }} />
              </Pressable>
              {!compact ? (
                <Row title={`画像 ${index + 1} を削除`} icon={{ ios: 'trash', android: 'delete' }}
                  iconColor={p.danger} compact onPress={() => setPendingDelete(image)} />
              ) : null}
            </View>
          ))}
        </View>
      </Group>
    ) : null}
    {images.length < transactionAttachmentLimit ? (
      <Group>
        <Row title="画像を添付" compact={compact}
          subtitle={compact ? undefined : `JPEG・PNG / 8 MB以下 / 1取引につき${transactionAttachmentLimit}枚まで`}
          icon={{ ios: 'paperclip', android: 'attach_file' }} chevron={!busy}
          onPress={busy ? undefined : () => void chooseImage()} />
      </Group>
    ) : null}
    {busy ? <ActivityIndicator accessibilityLabel="画像を保存しています" color={p.tint} /> : null}
    {!compact ? (
      <Text style={{ color: p.textSecondary, fontSize: 13, paddingHorizontal: 4 }}>
        画像はこの端末に保存され、家計データのバックアップには含まれません。
      </Text>
    ) : null}
    {error ? <Text accessibilityRole="alert" style={{ color: p.danger, paddingHorizontal: 4 }}>{error}</Text> : null}
    <Modal visible={!!preview} animationType="fade" onRequestClose={() => setPreview(undefined)}>
      <SafeAreaView style={{ flex: 1, backgroundColor: p.bg, padding: 12 }}>
        <Group><Row title="閉じる" icon={{ ios: 'xmark', android: 'close' }} onPress={() => setPreview(undefined)} /></Group>
        {preview && !previewError ? <Image source={{ uri: preview.uri }} contentFit="contain"
          accessible accessibilityLabel="添付画像" onError={() => setPreviewError(true)} style={{ flex: 1, marginTop: 12 }} /> : null}
        {previewError ? <Text style={{ color: p.danger, marginTop: 12 }}>画像を表示できませんでした。</Text> : null}
      </SafeAreaView>
    </Modal>
    <DeleteDialog visible={!!pendingDelete} heading="添付画像を削除しますか？"
      onCancel={() => setPendingDelete(undefined)} onDelete={removeImage} />
  </>;
}
