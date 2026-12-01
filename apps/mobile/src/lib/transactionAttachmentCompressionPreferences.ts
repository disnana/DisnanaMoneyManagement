import { readPreference, savePreference } from './preferences';

export const attachmentCompressionModes = {
  auto: { label: '自動', subtitle: 'JPEGとPNGをそれぞれの形式で保存します。画像が大きいときは縮小します。' },
  lossless: { label: '可逆 PNG', subtitle: '画像の解像度を保ち、PNGで保存します。' },
  lossy: { label: '非可逆 JPEG', subtitle: 'JPEGで保存容量を抑えます。透明部分は失われます。' },
} as const;

export const attachmentCompressionPresets = {
  speed: { label: '速さ優先', subtitle: '解像度を抑え、1回の変換で保存します。' },
  balanced: { label: 'バランス', subtitle: '細かい文字の読みやすさとファイルサイズを両立します。' },
  compression: { label: '圧縮率優先', subtitle: 'ファイルを小さくします。細かい文字や線は粗くなる場合があります。' },
} as const;

export type AttachmentCompressionMode = keyof typeof attachmentCompressionModes;
export type AttachmentCompressionPreset = keyof typeof attachmentCompressionPresets;
export type AttachmentCompressionPreferences = { mode: AttachmentCompressionMode; preset: AttachmentCompressionPreset };

export const defaultAttachmentCompression: Readonly<AttachmentCompressionPreferences> = { mode: 'auto', preset: 'balanced' };
const preferenceKey = 'dmm_attachment_compression';

export function readAttachmentCompressionPreferences(): AttachmentCompressionPreferences {
  const stored = readPreference(preferenceKey);
  if (!stored) return { ...defaultAttachmentCompression };
  try {
    const preference = JSON.parse(stored) as Partial<AttachmentCompressionPreferences> | null;
    const { mode, preset } = preference ?? {};
    return {
      mode: typeof mode === 'string' && Object.hasOwn(attachmentCompressionModes, mode) ? mode : defaultAttachmentCompression.mode,
      preset: typeof preset === 'string' && Object.hasOwn(attachmentCompressionPresets, preset) ? preset : defaultAttachmentCompression.preset,
    };
  } catch {
    return { ...defaultAttachmentCompression };
  }
}

export function saveAttachmentCompressionPreferences(preference: AttachmentCompressionPreferences): boolean {
  return savePreference(preferenceKey, JSON.stringify(preference));
}
