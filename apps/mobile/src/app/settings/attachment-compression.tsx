import { useState } from 'react';
import { Platform, Text } from 'react-native';
import { Stack } from 'expo-router';
import { pickOne } from '@/lib/pick';
import { usePalette } from '@/lib/theme';
import {
  transactionAttachmentLosslessMaxEdge, transactionAttachmentLosslessMaxPixels,
} from '@/lib/transactionAttachmentCompression';
import {
  attachmentCompressionModes, attachmentCompressionPresets, readAttachmentCompressionPreferences,
  saveAttachmentCompressionPreferences, type AttachmentCompressionMode, type AttachmentCompressionPreferences,
  type AttachmentCompressionPreset,
} from '@/lib/transactionAttachmentCompressionPreferences';
import { transactionAttachmentMaxBytes } from '@/lib/transactionAttachments';
import { Group, Row, Screen } from '@/ui/kit';

export default function AttachmentCompressionSettings() {
  const p = usePalette();
  const [preference, setPreference] = useState(readAttachmentCompressionPreferences);

  const save = (next: AttachmentCompressionPreferences) => {
    if (saveAttachmentCompressionPreferences(next)) setPreference(next);
  };
  const chooseMode = async () => {
    const selection = await pickOne('保存方法', Object.entries(attachmentCompressionModes).map(([id, option]) => ({
      id, ...option, selected: preference.mode === id,
    })));
    if (selection && Object.hasOwn(attachmentCompressionModes, selection)) {
      save({ ...preference, mode: selection as AttachmentCompressionMode });
    }
  };
  const choosePreset = async () => {
    const selection = await pickOne('JPEGの圧縮', Object.entries(attachmentCompressionPresets).map(([id, option]) => ({
      id, ...option, selected: preference.preset === id,
    })));
    if (selection && Object.hasOwn(attachmentCompressionPresets, selection)) {
      save({ ...preference, preset: selection as AttachmentCompressionPreset });
    }
  };
  const mode = attachmentCompressionModes[preference.mode];
  const preset = attachmentCompressionPresets[preference.preset];
  const hintStyle = { color: p.textSecondary, fontSize: 13, paddingHorizontal: 4 };

  return <>
    <Stack.Screen options={{ title: '添付画像の圧縮' }} />
    <Screen>
      {Platform.OS === 'android' ? <>
        <Group>
          <Row title="保存方法" right={mode.label} detail={mode.subtitle}
            icon={{ ios: 'photo', android: 'image' }} chevron onPress={() => void chooseMode()} />
          {preference.mode === 'lossy' ? <Row title="JPEGの圧縮" right={preset.label} detail={preset.subtitle}
            icon={{ ios: 'slider.horizontal.3', android: 'tune' }} chevron onPress={() => void choosePreset()} /> : null}
        </Group>
        <Text style={hintStyle}>この設定は今後手動で添付する画像に適用されます。</Text>
        {preference.mode === 'lossless' ? <Text style={hintStyle}>
          {`可逆 PNG の上限は長辺 ${transactionAttachmentLosslessMaxEdge} px、${transactionAttachmentLosslessMaxPixels / 10_000}万画素、保存時 ${transactionAttachmentMaxBytes / (1024 * 1024)} MBです。圧縮率はAndroid標準の設定を使います。`}
        </Text> : null}
      </> : <Text style={hintStyle}>この設定はAndroidで利用できます。</Text>}
    </Screen>
  </>;
}
