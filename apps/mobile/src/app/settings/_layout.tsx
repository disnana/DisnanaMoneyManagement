import { Stack, router, type NativeStackNavigationOptions } from 'expo-router';
import { Platform, View } from 'react-native';
import { HeaderAction } from '@/ui/HeaderAction';
import { tick } from '@/lib/haptics';
import { androidSettingsTransition, useAppReducedMotion } from '@/lib/motionPref';
import { developerSettingsAvailable } from '@/lib/performanceDiagnostics';
import { usePalette } from '@/lib/theme';

function goBackFromSettings() {
  if (router.canGoBack()) router.back();
  else router.replace('/accounts');
}

const androidBackButton = Platform.OS === 'android';

const settingsIndexOptions: NativeStackNavigationOptions = {
  title: '設定',
  ...(Platform.OS === 'ios' ? {
    unstable_headerLeftItems: () => [{
      type: 'button',
      icon: { type: 'sfSymbol', name: 'chevron.left' },
      label: '戻る',
      onPress: () => { tick(); goBackFromSettings(); },
    }],
  } : {
    headerLeft: () => {
      const action = <HeaderAction name={{ ios: 'chevron.left', android: 'arrow_back' }} label="戻る"
        outlined={androidBackButton} compact={androidBackButton} onPress={goBackFromSettings} />;
      return androidBackButton ? <View style={{ paddingEnd: 8 }}>{action}</View> : action;
    },
  }),
};

export default function Layout() {
  const p = usePalette();
  const reduceMotion = useAppReducedMotion();
  return (
    <Stack screenOptions={{
      ...androidSettingsTransition(reduceMotion),
      headerStyle: { backgroundColor: p.bg }, headerTintColor: p.text, headerShadowVisible: false,
      contentStyle: { backgroundColor: p.bg },
    }}>
      <Stack.Screen name="index" options={settingsIndexOptions} />
      <Stack.Protected guard={developerSettingsAvailable}>
        <Stack.Screen name="developer" />
      </Stack.Protected>
    </Stack>
  );
}
