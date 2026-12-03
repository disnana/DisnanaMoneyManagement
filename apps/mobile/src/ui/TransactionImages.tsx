import { useCallback, useRef, useState } from 'react';
import { ActivityIndicator, Modal, Platform, Pressable, ScrollView, Text, View } from 'react-native';
import { SymbolView } from 'expo-symbols';
import { pickTransactionImage } from '@/lib/pickTransactionImage';
import { Image } from 'expo-image';
import { useFocusEffect } from 'expo-router';
import { SafeAreaProvider, SafeAreaView } from 'react-native-safe-area-context';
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
                onPress={() => setPreview(image)}>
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
    {preview ? <AttachmentPreview uri={preview.uri} onClose={() => setPreview(undefined)} /> : null}
    <DeleteDialog visible={!!pendingDelete} heading="添付画像を削除しますか？"
      onCancel={() => setPendingDelete(undefined)} onDelete={removeImage} />
  </>;
}

function AttachmentPreview({ uri, onClose }: { uri: string; onClose: () => void }) {
  const p = usePalette();
  const [failed, setFailed] = useState(false);
  const [size, setSize] = useState({ width: 0, height: 0 });
  const image = (
    <Image source={{ uri }} contentFit="contain" cachePolicy="none" allowDownscaling={false}
      accessible accessibilityLabel="添付画像" onError={() => setFailed(true)}
      style={{ width: size.width, height: size.height }} />
  );

  return (
    <Modal animationType="fade" presentationStyle="fullScreen" onRequestClose={onClose}>
      <SafeAreaProvider>
        <SafeAreaView style={{ flex: 1, backgroundColor: p.bg }}>
          <View style={{ alignItems: 'flex-end', paddingHorizontal: 16, paddingVertical: 8 }}>
            <Pressable accessibilityRole="button" onPress={onClose}
              style={({ pressed }) => ({
                flexDirection: 'row', gap: 8, alignItems: 'center', justifyContent: 'center',
                minHeight: 48, paddingHorizontal: 14, borderRadius: 24,
                backgroundColor: pressed ? p.fill : p.card, borderWidth: 1, borderColor: p.outline,
              })}>
              <SymbolView name={{ ios: 'xmark', android: 'close' }} size={15} tintColor={p.text} />
              <Text style={{ color: p.text, fontSize: 15, fontWeight: '600' }}>閉じる</Text>
            </Pressable>
          </View>
          <View style={{ flex: 1 }} onLayout={({ nativeEvent: { layout: { width, height } } }) => {
            setSize((current) => current.width === width && current.height === height ? current : { width, height });
          }}>
            {failed ? (
              <Text accessibilityRole="alert" style={{ color: p.danger, margin: 16 }}>画像を表示できませんでした。</Text>
            ) : size.width > 0 && size.height > 0 ? (
              Platform.OS === 'ios' ? (
                <ScrollView key={`${size.width}:${size.height}`} style={{ flex: 1 }}
                  minimumZoomScale={1} maximumZoomScale={5} pinchGestureEnabled centerContent
                  contentInsetAdjustmentBehavior="never" showsHorizontalScrollIndicator={false} showsVerticalScrollIndicator={false}>
                  {image}
                </ScrollView>
              ) : image
            ) : null}
          </View>
        </SafeAreaView>
      </SafeAreaProvider>
    </Modal>
  );
}
