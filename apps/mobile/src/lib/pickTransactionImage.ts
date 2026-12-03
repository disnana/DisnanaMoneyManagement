import * as DocumentPicker from 'expo-document-picker';
import * as ImagePicker from 'expo-image-picker';
import { ImageManipulator, SaveFormat } from 'expo-image-manipulator';
import { inspectLocalImage, removeCachedImage } from './localImageFiles';
import { transactionAttachmentMaxBytes } from './transactionAttachments';
import { pickOne } from './pick';

export async function pickTransactionImage() {
  const source = await pickOne('画像を添付', [
    { id: 'camera', label: 'カメラ', icon: { ios: 'camera', android: 'photo_camera' } },
    { id: 'photos', label: '写真ライブラリ', icon: { ios: 'photo.on.rectangle', android: 'photo_library' } },
    { id: 'files', label: 'ファイル', icon: { ios: 'folder', android: 'folder' } },
  ], { layout: 'actions' });
  if (!source) return;

  let original: string | undefined;
  let output: string | undefined;
  let keep: string | undefined;
  try {
    if (source === 'files') {
      const result = await DocumentPicker.getDocumentAsync({
        type: ['image/jpeg', 'image/png'], copyToCacheDirectory: true,
      });
      if (result.canceled || !result.assets[0]) return;
      const asset = result.assets[0];
      original = asset.uri;
      const image = await inspectLocalImage(original).catch(() => undefined);
      if (!image || image.bytes > transactionAttachmentMaxBytes) {
        throw new Error('8 MB以下のJPEG・PNG画像を選んでください。');
      }
      keep = original;
      return { name: asset.name, uri: keep };
    }

    const options: ImagePicker.ImagePickerOptions = { mediaTypes: ['images'], exif: false };
    if (source === 'camera') {
      const permission = await ImagePicker.requestCameraPermissionsAsync();
      if (!permission.granted) throw new Error('端末の設定でカメラへのアクセスを許可してください。');
    }
    const result = source === 'camera'
      ? await ImagePicker.launchCameraAsync(options)
      : await ImagePicker.launchImageLibraryAsync({
          ...options, preferredAssetRepresentationMode: ImagePicker.UIImagePickerPreferredAssetRepresentationMode.Compatible,
        });
    if (result.canceled || !result.assets[0]) return;
    const asset = result.assets[0];
    original = asset.uri;
    const image = await inspectLocalImage(original).catch(() => undefined);
    if (image && image.bytes <= transactionAttachmentMaxBytes) {
      keep = original;
      return { name: asset.fileName ?? (image.type === 'image/png' ? '写真.png' : '写真.jpg'), uri: keep };
    }

    const context = ImageManipulator.manipulate(original, { maxWidth: 4096, maxHeight: 4096 });
    try {
      const rendered = await context.renderAsync();
      try {
        output = (await rendered.saveAsync({ format: SaveFormat.JPEG, compress: 0.85 })).uri;
      } finally {
        rendered.release();
      }
    } finally {
      context.release();
    }
    const converted = await inspectLocalImage(output);
    if (converted.bytes > transactionAttachmentMaxBytes) throw new Error('8 MB以下の画像を選んでください。');
    keep = output;
    return { name: (asset.fileName?.replace(/\.[^.]+$/, '') || '写真') + '.jpg', uri: keep };
  } finally {
    if (original && original !== keep) removeCachedImage(original);
    if (output && output !== keep) removeCachedImage(output);
  }
}
