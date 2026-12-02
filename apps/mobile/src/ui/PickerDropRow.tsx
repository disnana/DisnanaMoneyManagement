import { useCallback, useLayoutEffect, type ReactNode } from 'react';
import { View, type LayoutChangeEvent } from 'react-native';
import { GestureDetector, usePanGesture } from 'react-native-gesture-handler';
import Animated, {
  measure, scrollTo, useAnimatedRef, useAnimatedScrollHandler, useAnimatedStyle, useFrameCallback, useSharedValue,
} from 'react-native-reanimated';
import { scheduleOnRN } from 'react-native-worklets';
import { tick } from '@/lib/haptics';
import { usePalette } from '@/lib/theme';

type Target = { y: number; height: number };
type Position = { x: number; y: number };

export function usePickerDrop(onDrop: (item: string, target: string) => void) {
  const scrollRef = useAnimatedRef<Animated.ScrollView>();
  const targets = useSharedValue<Record<string, Target>>({});
  const source = useSharedValue<string | null>(null);
  const hover = useSharedValue<string | null>(null);
  const finger = useSharedValue<Position>({ x: 0, y: 0 });
  const startY = useSharedValue(0);
  const startOffset = useSharedValue(0);
  const offset = useSharedValue(0);
  const contentHeight = useSharedValue(0);
  const currentTarget = () => {
    'worklet';
    const viewport = measure(scrollRef);
    if (!viewport || finger.value.x < viewport.pageX || finger.value.x > viewport.pageX + viewport.width ||
      finger.value.y < viewport.pageY || finger.value.y > viewport.pageY + viewport.height) return null;
    const y = finger.value.y - viewport.pageY + offset.value;
    for (const [id, target] of Object.entries(targets.value)) {
      if (y >= target.y && y < target.y + target.height) return id;
    }
    return null;
  };
  const onScroll = useAnimatedScrollHandler(({ contentOffset }) => {
    offset.value = contentOffset.y;
    if (source.value) hover.value = currentTarget();
  });
  const frame = useFrameCallback(() => {
    if (!source.value) return;
    const viewport = measure(scrollRef);
    if (!viewport || finger.value.x < viewport.pageX || finger.value.x > viewport.pageX + viewport.width) return;
    const y = finger.value.y - viewport.pageY;
    const padding = 42;
    const speed = y < padding ? -Math.min(12, (padding - y) / 4) :
      y > viewport.height - padding ? Math.min(12, (y - viewport.height + padding) / 4) : 0;
    const next = Math.max(0, Math.min(contentHeight.value - viewport.height, offset.value + speed));
    if (speed && Math.abs(offset.value - next) > 0.5) scrollTo(scrollRef, 0, next, false);
  }, false);
  const start = () => { tick(); frame.setActive(true); };
  const stop = () => frame.setActive(false);
  const reset = useCallback(() => {
    frame.setActive(false);
    offset.value = 0;
    source.value = null;
    hover.value = null;
  }, [frame, offset, source, hover]);
  const measureTarget = useCallback((id: string, event: LayoutChangeEvent) => {
    const { y, height } = event.nativeEvent.layout;
    targets.modify((current) => {
      'worklet';
      return { ...current, [id]: { y, height } };
    });
  }, [targets]);
  const removeTarget = useCallback((id: string) => {
    targets.modify((current) => {
      'worklet';
      const next = { ...current };
      delete next[id];
      return next;
    });
  }, [targets]);

  return {
    scrollRef, onScroll, source, hover, finger, startY, startOffset, offset, currentTarget,
    start, stop, reset, onDrop, measureTarget, removeTarget,
    onContentSizeChange: (_width: number, height: number) => { contentHeight.value = height; },
  };
}

type PickerDrop = ReturnType<typeof usePickerDrop>;

export function PickerDropTarget({ id, drop, children }: { id: string; drop: PickerDrop; children: ReactNode }) {
  const p = usePalette();
  const { hover, measureTarget, removeTarget } = drop;
  useLayoutEffect(() => () => removeTarget(id), [id, removeTarget]);
  const style = useAnimatedStyle(() => ({
    backgroundColor: hover.value === id ? p.fill : 'transparent',
    borderColor: hover.value === id ? p.tint : 'transparent',
  }));
  return (
    <Animated.View collapsable={false} onLayout={(event) => measureTarget(id, event)}
      style={[{ borderRadius: 12, borderWidth: 1 }, style]}>
      {children}
    </Animated.View>
  );
}

export function PickerDraggableRow({ id, drop, children }: { id: string; drop: PickerDrop; children: ReactNode }) {
  const p = usePalette();
  const { source, hover, finger, startY, startOffset, offset, currentTarget, start, stop, onDrop } = drop;
  const gesture = usePanGesture({
    activateAfterLongPress: 240,
    maxPointers: 1,
    onActivate: ({ absoluteX, absoluteY }) => {
      'worklet';
      source.value = id;
      finger.value = { x: absoluteX, y: absoluteY };
      startY.value = absoluteY;
      startOffset.value = offset.value;
      scheduleOnRN(start);
    },
    onUpdate: ({ absoluteX, absoluteY }) => {
      'worklet';
      finger.value = { x: absoluteX, y: absoluteY };
      hover.value = currentTarget();
    },
    onDeactivate: ({ canceled, absoluteX, absoluteY }) => {
      'worklet';
      finger.value = { x: absoluteX, y: absoluteY };
      const moved = Math.abs(absoluteY - startY.value) + Math.abs(offset.value - startOffset.value) > 8;
      const destination = !canceled && moved ? currentTarget() : null;
      source.value = null;
      hover.value = null;
      scheduleOnRN(stop);
      if (destination) scheduleOnRN(onDrop, id, destination);
    },
  });
  const style = useAnimatedStyle(() => {
    const active = source.value === id;
    return {
      transform: [{ translateY: active ? finger.value.y - startY.value + offset.value - startOffset.value : 0 }],
      zIndex: active ? 2 : 0,
      backgroundColor: active ? p.fill : 'transparent',
    };
  });
  return (
    <GestureDetector gesture={gesture} touchAction="pan-y">
      <Animated.View collapsable={false} style={[{ borderRadius: 12 }, style]}>
        {children}
      </Animated.View>
    </GestureDetector>
  );
}
