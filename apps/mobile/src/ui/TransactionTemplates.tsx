import { useRef, useState } from 'react';
import { Alert } from 'react-native';
import { formatJPY } from '@dmm/core/utils/format';
import { pickOne, type PickOption } from '@/lib/pick';
import {
  deleteTransactionTemplate, readTransactionTemplates, saveTransactionTemplate, type TransactionTemplateFields,
} from '@/lib/transactionTemplates';
import { DeleteDialog } from './DeleteDialog';
import { Group, Row } from './kit';

const typeLabels = { income: '収入', expense: '支出', transfer: '振替' };
const templateIcon = { ios: 'doc.on.doc', android: 'content_copy' } as const;

export function TransactionTemplates({ fields, name, onApply }: {
  fields: TransactionTemplateFields;
  name: string;
  onApply: (fields: TransactionTemplateFields) => void;
}) {
  const picking = useRef(false);
  const [pendingDeletion, setPendingDeletion] = useState<{ id: string; name: string }>();

  const open = async () => {
    if (picking.current) return;
    picking.current = true;
    try {
      const templates = readTransactionTemplates();
      const options = templates.map<PickOption>((item) => ({
        id: item.id,
        label: item.name,
        subtitle: item.fields.amount ? `${typeLabels[item.fields.type]} · ${formatJPY(Number(item.fields.amount))}` :
          typeLabels[item.fields.type],
        icon: templateIcon,
      }));
      const picked = await pickOne('取引テンプレート', [
        ...options,
        { id: 'save', label: '現在の入力をテンプレートに保存', icon: { ios: 'plus', android: 'add' } },
        ...(options.length ? [{
          id: 'delete', label: 'テンプレートを削除', icon: { ios: 'trash', android: 'delete' },
        } satisfies PickOption] : []),
      ]);
      if (picked === 'save') {
        const destination = options.length ? await pickOne('テンプレートの保存先', [
          { id: 'new', label: '新しいテンプレートとして保存', icon: { ios: 'plus', android: 'add' } },
          ...options.map<PickOption>((option) => ({
            ...option, label: `${option.label}に上書き`, icon: { ios: 'pencil', android: 'edit' },
          })),
        ]) : 'new';
        if (!destination) return;
        const existingId = destination === 'new' ? undefined : destination;
        saveTransactionTemplate(name, fields, existingId);
        Alert.alert(existingId ? 'テンプレートを更新しました' : 'テンプレートを保存しました');
        return;
      }
      if (picked === 'delete') {
        const selection = await pickOne('削除するテンプレート', options);
        const item = templates.find((template) => template.id === selection);
        if (item) setPendingDeletion(item);
        return;
      }
      const item = templates.find((template) => template.id === picked);
      if (item) onApply(item.fields);
    } catch {
      Alert.alert('テンプレートを操作できませんでした');
    } finally {
      picking.current = false;
    }
  };

  return (
    <>
      <Group><Row icon={templateIcon} title="テンプレート" chevron onPress={() => { void open(); }} /></Group>
      <DeleteDialog visible={!!pendingDeletion} title={pendingDeletion?.name} heading="テンプレートを削除しますか？"
        onCancel={() => setPendingDeletion(undefined)} onDelete={() => {
          if (!pendingDeletion) return;
          try {
            deleteTransactionTemplate(pendingDeletion.id);
            setPendingDeletion(undefined);
          } catch {
            Alert.alert('テンプレートを削除できませんでした');
          }
        }} />
    </>
  );
}
