import { useMemo, useState } from 'react';
import { Platform, ScrollView, Text, View } from 'react-native';
import { Image } from 'expo-image';
import { Stack, useLocalSearchParams } from 'expo-router';
import { SafeAreaView } from 'react-native-safe-area-context';
import { usePalette } from '@/lib/theme';
import { listTransactionAttachments } from '@/lib/transactionAttachments';

export default function TransactionImageScreen() {
  const { id, name } = useLocalSearchParams<{ id?: string; name?: string }>();
  const p = usePalette();
  const uri = useMemo(() => {
    if (typeof id !== 'string' || typeof name !== 'string') return undefined;
    try {
      return listTransactionAttachments(id).find((file) => file.name === name)?.uri;
    } catch {
      return undefined;
    }
  }, [id, name]);

  return (
    <>
      <Stack.Screen options={{ title: '添付画像' }} />
      <SafeAreaView edges={['bottom', 'left', 'right']} style={{ flex: 1, backgroundColor: p.bg }}>
        {uri ? <ZoomableImage key={uri} uri={uri} /> : (
          <Text accessibilityRole="alert" style={{ color: p.danger, margin: 16 }}>画像を表示できませんでした。</Text>
        )}
      </SafeAreaView>
    </>
  );
}

function ZoomableImage({ uri }: { uri: string }) {
  const p = usePalette();
  const [failed, setFailed] = useState(false);
  const [size, setSize] = useState({ width: 0, height: 0 });
  const image = (
    <Image source={{ uri }} contentFit="contain" cachePolicy="none" allowDownscaling={false}
      accessible accessibilityLabel="添付画像" onError={() => setFailed(true)}
      style={{ width: size.width, height: size.height }} />
  );

  return (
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
  );
}
