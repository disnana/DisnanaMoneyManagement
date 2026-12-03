import { useEffect, useState } from 'react';
import { Image } from 'expo-image';
import { AppState, Pressable, StyleSheet, useWindowDimensions } from 'react-native';

const durationMs = 2000;
const loadDeadlineMs = durationMs + 550;
const artwork = { left: 117, top: 357, width: 236, height: 238 } as const;

type LaunchMotionProps = {
  dark: boolean;
  background: string;
  onDismiss: () => void;
};

export function LaunchMotion({ dark, background, onDismiss }: LaunchMotionProps) {
  const [displayed, setDisplayed] = useState(false);
  const { width, height } = useWindowDimensions();
  // Fit the original 480 × 1040 canvas, but decode only the artwork rectangle.
  const scale = Math.min(width / 480, height / 1040);
  const art = {
    position: 'absolute' as const,
    left: (width - 480 * scale) / 2 + artwork.left * scale,
    top: (height - 1040 * scale) / 2 + artwork.top * scale,
    width: artwork.width * scale,
    height: artwork.height * scale,
  };

  useEffect(() => {
    const deadline = setTimeout(onDismiss, loadDeadlineMs);
    const subscription = AppState.addEventListener('change', (state) => {
      if (state !== 'active') onDismiss();
    });
    return () => {
      clearTimeout(deadline);
      subscription.remove();
    };
  }, [onDismiss]);

  useEffect(() => {
    if (!displayed) return;
    const end = setTimeout(onDismiss, durationMs);
    return () => clearTimeout(end);
  }, [displayed, onDismiss]);

  return (
    <Pressable onPress={onDismiss} accessibilityRole="button" accessibilityLabel="起動演出をスキップ"
      accessibilityViewIsModal
      style={[StyleSheet.absoluteFill, { backgroundColor: background, zIndex: 20 }]}>
      <Image source={dark ? require('../../assets/launch/launch-dark.webp') : require('../../assets/launch/launch-light.webp')}
        style={art} contentFit="contain" cachePolicy="none" autoplay useAppleWebpCodec={false}
        onDisplay={() => setDisplayed(true)} onError={onDismiss} />
    </Pressable>
  );
}
