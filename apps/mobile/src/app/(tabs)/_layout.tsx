import { useCallback, useLayoutEffect, useRef, type ComponentProps, type ReactNode } from 'react';
import { TabList, TabSlot, TabTrigger, useTabsWithChildren, type TabTriggerSlotProps } from 'expo-router/ui';
import { Platform, Pressable, Text, View } from 'react-native';
import Animated, { interpolateColor, useAnimatedStyle, useSharedValue, withTiming } from 'react-native-reanimated';
import { SafeAreaView } from 'react-native-safe-area-context';
import { Screen as NativeScreen } from 'react-native-screens';
import { SymbolView, type SymbolViewProps } from 'expo-symbols';
import { getCurrentMonthKey } from '@dmm/core/utils/format';
import { useAppReducedMotion } from '@/lib/motionPref';
import { tick } from '@/lib/haptics';
import { useFinance } from '@/lib/store';
import { finishTabTiming, startTabTiming } from '@/lib/performanceDiagnostics';
import { usePalette } from '@/lib/theme';
import { AddButton } from '@/ui/AddButton';

type Tab = 'home' | 'transactions' | 'analytics' | 'accounts';
type MonthReset = { tab: Tab; month: string };
const keepPreviousTab = Platform.OS === 'android' || Platform.OS === 'ios';

function previousTabKey(history: readonly unknown[] | undefined, focusedKey: string | undefined) {
  let previous: string | undefined;
  for (const entry of history ?? []) {
    if (entry && typeof entry === 'object' && 'type' in entry && entry.type === 'route' &&
      'key' in entry && typeof entry.key === 'string' && entry.key !== focusedKey) {
      previous = entry.key;
    }
  }
  return previous;
}

function TabButton({ label, icon, isFocused, onPress, onSwitch, ...props }: ComponentProps<typeof Pressable> & Pick<TabTriggerSlotProps, 'href' | 'isFocused'> & {
  label: string;
  icon: SymbolViewProps['name'];
  onSwitch: () => void;
}) {
  const p = usePalette();
  const reduceMotion = useAppReducedMotion();
  const emphasis = useSharedValue(0);
  const restColor = isFocused ? p.fill : 'transparent';
  const pressedColor = `${p.tint}42`;
  const capsule = useAnimatedStyle(() => ({
    backgroundColor: interpolateColor(emphasis.value, [0, 1], [restColor, pressedColor]),
    transform: [{ scale: reduceMotion ? 1 : 1 - emphasis.value * 0.05 }],
  }));
  const color = isFocused ? p.tint : p.textSecondary;
  return (
    <Pressable {...props} accessibilityRole="tab" accessibilityState={{ selected: !!isFocused }} accessibilityLabel={label}
      onPress={(event) => {
        if (!isFocused && !event.isDefaultPrevented()) onSwitch();
        onPress?.(event);
      }}
      onPressIn={() => {
        emphasis.value = reduceMotion ? 1 : withTiming(1, { duration: 65 });
        tick();
      }}
      onPressOut={() => { emphasis.value = reduceMotion ? 0 : withTiming(0, { duration: 185 }); }}
      style={{ flex: 1, minHeight: 52, alignItems: 'center', justifyContent: 'center', gap: 3 }}>
      <Animated.View style={[{ width: 52, height: 30, maxWidth: '100%', borderRadius: 15, alignItems: 'center', justifyContent: 'center' }, capsule]}>
        <SymbolView name={icon} size={21} tintColor={color} />
      </Animated.View>
      <Text style={{ color, fontSize: 11, fontWeight: isFocused ? '700' : '500' }}>{label}</Text>
    </Pressable>
  );
}

function TabContent({ children, tabName, focused, reset, onMonthReset }: {
  tabName: string;
  focused: boolean;
  children: ReactNode;
  reset?: MonthReset;
  onMonthReset: (reset: MonthReset) => void;
}) {
  const { month, setMonth } = useFinance();
  const applied = useRef<MonthReset | undefined>(undefined);
  const requestedMonth = reset && reset !== applied.current ? reset.month : undefined;

  useLayoutEffect(() => {
    if (!focused) return;
    if (!requestedMonth || requestedMonth === month) finishTabTiming(tabName);
    if (!reset || !requestedMonth) return;
    applied.current = reset;
    if (requestedMonth !== month) setMonth(requestedMonth);
    onMonthReset(reset);
  }, [focused, month, onMonthReset, requestedMonth, reset, setMonth, tabName]);

  // Reset the destination before its first render when the old tab was in another month.
  return requestedMonth && month !== requestedMonth ? null : children;
}

export default function TabsLayout() {
  const p = usePalette();
  // TabSlot already renders the destination after navigation, so recording the
  // pending month does not need to schedule a second render of the tab bar.
  const pendingReset = useRef<MonthReset | undefined>(undefined);
  const directVisits = useRef(new Map<string, number>());
  const clearMonthReset = useCallback((reset: MonthReset) => {
    if (pendingReset.current === reset) pendingReset.current = undefined;
  }, []);
  const tab = (name: Tab, label: string, icon: SymbolViewProps['name']) => (
    <TabTrigger name={name} href={`/${name}`} resetOnFocus asChild>
      <TabButton label={label} icon={icon} onSwitch={() => {
        startTabTiming(name);
        // Explicit tab selection has always opened a fresh root screen. History
        // navigation can reuse the last visit without changing that behavior.
        directVisits.current.set(name, (directVisits.current.get(name) ?? 0) + 1);
        pendingReset.current = { tab: name, month: getCurrentMonthKey() };
      }} />
    </TabTrigger>
  );
  const tabList = (
    <TabList asChild>
      <SafeAreaView edges={['left', 'right', 'bottom']} style={{
        backgroundColor: p.card, borderTopWidth: 1, borderTopColor: p.fill,
        alignItems: 'center', gap: 4, paddingHorizontal: 8, paddingTop: 6, paddingBottom: 6,
      }}>
        {tab('home', 'ホーム', { ios: 'house', android: 'home' })}
        {tab('transactions', '取引', { ios: 'list.bullet.rectangle', android: 'receipt_long' })}
        <AddButton />
        {tab('analytics', '分析', { ios: 'chart.pie', android: 'pie_chart' })}
        {tab('accounts', '口座', { ios: 'wallet.pass', android: 'account_balance_wallet' })}
      </SafeAreaView>
    </TabList>
  );
  const { NavigationContent, state } = useTabsWithChildren({ children: tabList, backBehavior: 'history' });
  const previousKey = keepPreviousTab ? previousTabKey(state.history, state.routes[state.index]?.key) : undefined;

  return (
    <View style={{ flex: 1, backgroundColor: p.bg }}>
      <NavigationContent>
        <TabSlot renderFn={(descriptor, { isFocused, loaded, detachInactiveScreens }) => {
          const { key, name } = descriptor.route;
          if (!isFocused && (key !== previousKey || !detachInactiveScreens || !loaded || descriptor.options.unmountOnBlur)) return null;
          return (
            <NativeScreen enabled={detachInactiveScreens} activityState={isFocused ? 2 : 0} freezeOnBlur
              accessibilityElementsHidden={!isFocused} importantForAccessibility={isFocused ? 'auto' : 'no-hide-descendants'}
              style={{ flex: 1, backgroundColor: p.bg, display: isFocused ? 'flex' : 'none' }}>
              <TabContent key={directVisits.current.get(name) ?? 0} tabName={name} focused={isFocused}
                reset={isFocused && pendingReset.current?.tab === name ? pendingReset.current : undefined}
                onMonthReset={clearMonthReset}>
                {descriptor.render()}
              </TabContent>
            </NativeScreen>
          );
        }} />
        {tabList}
      </NavigationContent>
    </View>
  );
}
