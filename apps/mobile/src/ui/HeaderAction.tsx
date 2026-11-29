import { Pressable, View, type PressableProps } from 'react-native';
import { SymbolView, type SymbolViewProps } from 'expo-symbols';
import { usePalette } from '@/lib/theme';
import { tick } from '@/lib/haptics';

export function HeaderAction({ name, label, onPress, selected, accent, circular, compact = false, outlined = false, disabled }: {
  name: SymbolViewProps['name'];
  label: string;
  onPress: NonNullable<PressableProps['onPress']>;
  selected?: boolean;
  accent?: boolean;
  circular?: boolean;
  compact?: boolean;
  outlined?: boolean;
  disabled?: boolean;
}) {
  const p = usePalette();
  const touchSize = compact ? 48 : 44;
  const visualSize = compact ? 32 : touchSize;
  const subtleOutline = p.separator === 'transparent' ? `${p.outline}70` : p.separator;
  const surface = (pressed: boolean) => ({
    borderRadius: outlined ? 8 : circular || accent ? visualSize / 2 : 12,
    backgroundColor: circular && pressed && accent ? p.tint : circular || selected || pressed ? p.fill : 'transparent',
    borderWidth: circular || outlined ? 1 : 0,
    borderColor: outlined ? subtleOutline : p.outline,
  });
  return (
    <Pressable accessibilityRole="button" accessibilityLabel={label} accessibilityState={{ selected, disabled }} disabled={disabled}
      onPress={(event) => { tick(); onPress(event); }}
      style={({ pressed }) => ({
        width: touchSize, height: touchSize, alignItems: 'center', justifyContent: 'center',
        ...(compact ? null : surface(pressed)),
        opacity: disabled ? 0.45 : circular && pressed && !accent ? 0.7 : 1,
      })}>
      {({ pressed }) => {
        const icon = <SymbolView name={name} size={compact ? (outlined ? 20 : 18) : accent ? 22 : 20}
          tintColor={circular && pressed && accent ? p.onTint : selected || accent ? p.tint : p.text} />;
        return compact ? (
          <View style={{ width: visualSize, height: visualSize, alignItems: 'center', justifyContent: 'center', ...surface(pressed) }}>
            {icon}
          </View>
        ) : icon;
      }}
    </Pressable>
  );
}
