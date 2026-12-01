import { useState } from 'react';
import { Modal, Pressable, ScrollView, Text, View } from 'react-native';
import { Image } from 'expo-image';
import { SafeAreaView } from 'react-native-safe-area-context';
import { usePalette } from '@/lib/theme';
import { Group, Row } from './kit';

type ViewerImage = { uri: string; label: string };

export function AttachmentImageViewer({ image, onClose }: {
  image: ViewerImage | undefined;
  onClose: () => void;
}) {
  if (!image) return null;
  return <Modal visible animationType="fade" onRequestClose={onClose}>
    <ImagePage key={image.uri} image={image} onClose={onClose} />
  </Modal>;
}

function ImagePage({ image, onClose }: { image: ViewerImage; onClose: () => void }) {
  const p = usePalette();
  const [viewport, setViewport] = useState({ width: 0, height: 0 });
  const [aspectRatio, setAspectRatio] = useState<number>();
  const [zoom, setZoom] = useState(0);
  const [failed, setFailed] = useState(false);
  const width = aspectRatio && zoom > 0 ? viewport.width * zoom : viewport.width;
  const height = aspectRatio && zoom > 0 ? width / aspectRatio : viewport.height;

  return <SafeAreaView style={{ flex: 1, backgroundColor: p.bg, padding: 12, gap: 8 }}>
    <Group>
      <Row title="閉じる" icon={{ ios: 'xmark', android: 'close' }} onPress={onClose} />
    </Group>
    <Text accessibilityRole="header" style={{ color: p.text, fontSize: 16, fontWeight: '600' }}>{image.label}</Text>
    {aspectRatio && !failed ? <View style={{ flexDirection: 'row', gap: 8 }}>
      <ZoomControl label="全体" value={0} current={zoom} onSelect={setZoom} />
      <ZoomControl label="幅に合わせる" value={1} current={zoom} onSelect={setZoom} />
      <ZoomControl label="拡大" value={2} current={zoom} onSelect={setZoom} />
    </View> : null}
    <View style={{ flex: 1 }} onLayout={({ nativeEvent }) => {
      const { width: nextWidth, height: nextHeight } = nativeEvent.layout;
      setViewport((current) => current.width === nextWidth && current.height === nextHeight
        ? current : { width: nextWidth, height: nextHeight });
    }}>
      {failed ? <Text accessibilityRole="alert" style={{ color: p.danger }}>画像を表示できませんでした。</Text> : null}
      {!failed && width > 0 && height > 0 ? <ScrollView key={zoom} horizontal nestedScrollEnabled
        scrollEnabled={zoom > 1}>
        <ScrollView nestedScrollEnabled style={{ width, height: viewport.height }} scrollEnabled={zoom > 0}>
          <Image source={{ uri: image.uri }} contentFit="contain" cachePolicy="none"
            accessible accessibilityLabel={image.label} style={{ width, height }}
            onLoad={({ source }) => {
              const ratio = source.width / source.height;
              if (Number.isFinite(ratio) && ratio > 0) setAspectRatio(ratio);
            }} onError={() => setFailed(true)} />
        </ScrollView>
      </ScrollView> : null}
    </View>
  </SafeAreaView>;
}

function ZoomControl({ label, value, current, onSelect }: {
  label: string;
  value: number;
  current: number;
  onSelect: (value: number) => void;
}) {
  const p = usePalette();
  const selected = value === current;
  return <Pressable accessibilityRole="button" accessibilityState={{ selected }}
    onPress={() => onSelect(value)} style={{
      flex: 1, minHeight: 48, paddingHorizontal: 8, paddingVertical: 6,
      backgroundColor: selected ? p.fill : p.bg, borderRadius: 16,
      alignItems: 'center', justifyContent: 'center',
    }}>
    <Text style={{ color: selected ? p.text : p.textSecondary, textAlign: 'center', fontWeight: selected ? '700' : '500' }}>{label}</Text>
  </Pressable>;
}
