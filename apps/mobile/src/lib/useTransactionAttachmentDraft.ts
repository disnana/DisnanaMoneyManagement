import { useEffect, useRef, useState } from 'react';
import { Alert } from 'react-native';
import * as DocumentPicker from 'expo-document-picker';
import { inspectLocalImage, removeCachedImage } from './localImageFiles';
import { attachTransactionImage, transactionAttachmentLimit, transactionAttachmentMaxBytes } from './transactionAttachments';

type DraftImage = { name: string; uri: string };

export function useTransactionAttachmentDraft() {
  const [images, setImages] = useState<DraftImage[]>([]);
  const [busy, setBusy] = useState(false);
  const current = useRef<DraftImage[]>([]);
  const live = useRef(true);
  const picking = useRef(false);
  const saving = useRef(false);

  useEffect(() => {
    live.current = true;
    return () => {
      live.current = false;
      if (!saving.current) current.current.forEach(({ uri }) => removeCachedImage(uri));
    };
  }, []);

  const select = async () => {
    if (picking.current || saving.current || current.current.length >= transactionAttachmentLimit) return;
    picking.current = true;
    setBusy(true);
    let temporaryURI: string | undefined;
    try {
      const result = await DocumentPicker.getDocumentAsync({
        type: ['image/jpeg', 'image/png'], copyToCacheDirectory: true,
      });
      if (result.canceled) return;
      const asset = result.assets[0];
      temporaryURI = asset?.uri;
      if (!asset || !live.current) return;
      const { bytes } = await inspectLocalImage(asset.uri);
      if (bytes > transactionAttachmentMaxBytes) throw new Error('画像の容量超過');
      if (!live.current) return;
      current.current = [...current.current, { name: asset.name, uri: asset.uri }];
      temporaryURI = undefined;
      setImages(current.current);
    } catch {
      if (live.current) Alert.alert('画像を追加できませんでした', '8 MB以下のJPEG・PNG画像を選んでください。');
    } finally {
      if (temporaryURI) removeCachedImage(temporaryURI);
      picking.current = false;
      if (live.current) setBusy(false);
    }
  };

  const remove = (uri: string) => {
    if (saving.current) return;
    removeCachedImage(uri);
    current.current = current.current.filter((image) => image.uri !== uri);
    setImages(current.current);
  };

  const save = async (createTransaction: () => Promise<string | null>) => {
    if (picking.current) return { id: null, failed: 0 };
    saving.current = true;
    let id: string | null = null;
    let failed = 0;
    try {
      id = await createTransaction();
      if (id) {
        for (const { uri } of current.current) {
          try {
            if (!await attachTransactionImage(id, uri, () => true)) failed += 1;
          } catch {
            failed += 1;
          }
        }
      }
      return { id, failed };
    } finally {
      if (id || !live.current) {
        current.current.forEach(({ uri }) => removeCachedImage(uri));
        current.current = [];
        if (live.current) setImages([]);
      }
      saving.current = false;
    }
  };

  return { images, busy, select, remove, save };
}
