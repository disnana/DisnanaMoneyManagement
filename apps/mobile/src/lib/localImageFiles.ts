import { File, Paths } from 'expo-file-system';

export type LocalImageMimeType = 'image/jpeg' | 'image/png';

export function localImageMimeType(signature: Uint8Array): LocalImageMimeType | undefined {
  if (signature[0] === 0xff && signature[1] === 0xd8 && signature[2] === 0xff) return 'image/jpeg';
  const pngSignature = [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a];
  if (pngSignature.every((byte, index) => signature[index] === byte)) return 'image/png';
  return undefined;
}

export async function inspectLocalImage(uri: string): Promise<{ type: LocalImageMimeType; bytes: number }> {
  const file = new File(uri);
  if (!file.exists || file.size < 8) throw new Error('画像を読み込めませんでした。');

  const handle = file.open();
  try {
    const type = localImageMimeType(await handle.readBytes(8));
    if (!type) throw new Error('JPEGまたはPNGの画像を選んでください。');
    return { type, bytes: file.size };
  } finally {
    handle.close();
  }
}

export function removeCachedImage(uri: string) {
  try {
    const cacheURI = Paths.cache.uri;
    if (!cacheURI.startsWith('file:///') || !uri.startsWith('file:///') || /[?#]/.test(uri)) return;
    // React Native's URL.pathname only parses HTTP(S) URLs.
    const cachePath = decodeURIComponent(cacheURI.slice('file://'.length)).replace(/\/+$/, '') + '/';
    const targetPath = decodeURIComponent(uri.slice('file://'.length));
    if (!targetPath.startsWith(cachePath) || targetPath === cachePath ||
        /[\\\0]/.test(targetPath) || targetPath.split('/').some((segment) => segment === '..' || segment === '.')) return;
    const file = new File(uri);
    if (file.exists) file.delete();
  } catch {
    // The operating system may already have cleared the picker cache.
  }
}
