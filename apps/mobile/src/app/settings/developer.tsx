import { useState } from 'react';
import { Text } from 'react-native';
import { Redirect, Stack } from 'expo-router';
import * as Clipboard from 'expo-clipboard';
import {
  clearPerformanceSamples, developerSettingsAvailable, formatPerformanceSample, setPerformanceDiagnosticsEnabled,
  setRustSearchEnabled, usePerformanceDiagnostics,
} from '@/lib/performanceDiagnostics';
import { rustFinanceAvailable } from '@/lib/rustFinance';
import { usePalette } from '@/lib/theme';
import { Group, Row, Screen, SectionTitle } from '@/ui/kit';
import { SettingsSwitchRow } from '@/ui/SettingsSwitchRow';

export default function DeveloperSettings() {
  if (!developerSettingsAvailable) return <Redirect href="/settings" />;
  return <PerformanceSettings />;
}

function PerformanceSettings() {
  const p = usePalette();
  const { enabled, rustSearchEnabled, samples } = usePerformanceDiagnostics();
  const [feedback, setFeedback] = useState('');
  const lines = samples.map(formatPerformanceSample);
  return (
    <>
      <Stack.Screen options={{ title: '開発者設定' }} />
      <Screen>
        <Group>
          <SettingsSwitchRow title="パフォーマンス診断"
            subtitle="タブ切り替えと取引検索の処理時間を計測"
            icon={{ ios: 'timer', android: 'timer' }}
            checked={enabled} onChange={setPerformanceDiagnosticsEnabled} />
          {rustFinanceAvailable ? (
            <SettingsSwitchRow title="取引検索にRustを使う"
              subtitle="検索対象が5,000件以上のときに使用。オフでTypeScriptと比較できます"
              icon={{ ios: 'magnifyingglass', android: 'search' }}
              checked={rustSearchEnabled} onChange={setRustSearchEnabled} />
          ) : null}
        </Group>
        <Text style={{ color: p.textSecondary, fontSize: 13 }}>
          計測値はアプリを終了すると消えます。取引内容の記録や自動送信は行いません。
        </Text>
        <SectionTitle>直近の計測</SectionTitle>
        {lines.length ? (
          <>
            <Group>
              <Row title="計測値をコピー" icon={{ ios: 'doc.on.doc', android: 'content_copy' }} onPress={async () => {
                const ok = await Clipboard.setStringAsync(lines.join('\n')).catch(() => false);
                setFeedback(ok ? 'コピーしました' : 'コピーできませんでした');
              }} />
              <Row title="計測値を消去" icon={{ ios: 'trash', android: 'delete' }} onPress={() => {
                clearPerformanceSamples();
                setFeedback('');
              }} />
            </Group>
            <Text selectable style={{ color: p.text, fontSize: 15, fontVariant: ['tabular-nums'], lineHeight: 24 }}>
              {lines.join('\n')}
            </Text>
          </>
        ) : <Text style={{ color: p.textSecondary }}>計測値はまだありません。</Text>}
        {feedback ? <Text accessibilityLiveRegion="polite" style={{ color: p.textSecondary }}>{feedback}</Text> : null}
      </Screen>
    </>
  );
}
