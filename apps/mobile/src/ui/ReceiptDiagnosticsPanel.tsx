import { useState, useSyncExternalStore } from 'react';
import { Alert, Share, Text, View } from 'react-native';
import { checkAndroidReceiptUpload } from '@/lib/androidAccount';
import {
  clearReceiptDiagnostics, getReceiptDiagnostics, getReceiptDiagnosticsEnabled, setReceiptDiagnosticsEnabled, subscribeReceiptDiagnostics,
} from '@/lib/receiptDiagnostics';
import { usePalette } from '@/lib/theme';
import { Group, Row } from '@/ui/kit';
import { SettingsSwitchRow } from '@/ui/SettingsSwitchRow';

export function ReceiptDiagnosticsPanel() {
  const [open, setOpen] = useState(false);
  return <Group>
    <Row title={open ? '通信診断を閉じる' : '通信診断'} icon={{ ios: 'waveform.path.ecg', android: 'network_check' }} chevron={!open} onPress={() => setOpen(!open)} />
    {open ? <ReceiptDiagnosticSettings /> : null}
  </Group>;
}

function ReceiptDiagnosticSettings() {
  const enabled = useSyncExternalStore(subscribeReceiptDiagnostics, getReceiptDiagnosticsEnabled, getReceiptDiagnosticsEnabled);
  return <>
    <SettingsSwitchRow title="通信ログを記録する" subtitle="設定は保存されます。ログは端末内に残り、アプリの再起動で消えます。"
      checked={enabled} onChange={setReceiptDiagnosticsEnabled} />
    {enabled ? <><ReceiptChallengeCheck /><ReceiptDiagnosticLog /></> : null}
  </>;
}

function ReceiptChallengeCheck() {
  const [status, setStatus] = useState<'idle' | 'running' | 'success' | 'failed'>('idle');
  const subtitle = {
    idle: '画像を送信せずに、担当ノードへの送信前の通信を確認します。',
    running: '担当ノードに接続しています。',
    success: '送信前の通信は正常でした。',
    failed: '送信前の通信を確認できませんでした。下の通信ログを確認してください。',
  }[status];
  async function check() {
    setStatus('running');
    try {
      await checkAndroidReceiptUpload();
      setStatus('success');
    } catch {
      setStatus('failed');
    }
  }
  return <Row title="送信前の通信をテスト" subtitle={subtitle}
    onPress={status === 'running' ? undefined : () => void check()} />;
}

async function shareReceiptDiagnostics() {
  const entries = getReceiptDiagnostics();
  if (!getReceiptDiagnosticsEnabled() || !entries.length) return;
  try {
    await Share.share({ title: 'AIレシートの通信ログ', message: `AIレシートの通信ログ (UTC)\n\n${entries.join('\n')}` });
  } catch {
    Alert.alert('通信ログを共有できませんでした');
  }
}

function ReceiptDiagnosticLog() {
  const p = usePalette();
  const entries = useSyncExternalStore(subscribeReceiptDiagnostics, getReceiptDiagnostics, getReceiptDiagnostics);

  if (!entries.length) return <Row title="通信の記録はありません" subtitle="問題が起きた操作を試すと、ここに記録されます。" />;
  return <View style={{ gap: 8, paddingTop: 12 }}>
    <View style={{ paddingHorizontal: 16, gap: 8 }}>
      <Text style={{ color: p.textSecondary, fontSize: 13 }}>UTCで表示しています。記録は長押しでコピーできます。</Text>
      <Text selectable style={{ color: p.text, fontFamily: 'monospace', fontSize: 13, lineHeight: 20 }}>
        {entries.join('\n\n')}
      </Text>
    </View>
    <Row title="通信ログを共有" onPress={() => void shareReceiptDiagnostics()} />
    <Row title="通信ログを消去" onPress={clearReceiptDiagnostics} />
  </View>;
}
