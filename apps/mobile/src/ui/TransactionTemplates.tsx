import { useRef, useState } from 'react';
import { Alert } from 'react-native';
import { formatJPY } from '@dmm/core/utils/format';
import { pickOne } from '@/lib/pick';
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
      const picked = await pickOne('取引テンプレート', [
        { id: 'save', label: '現在の入力をテンプレートに保存', icon: { ios: 'plus', android: 'add' } },
        ...templates.map((item) => ({
          id: item.id,
          label: item.name,
          subtitle: item.fields.amount ? `${typeLabels[item.fields.type]} · ${formatJPY(Number(item.fields.amount))}` :
            typeLabels[item.fields.type],
          icon: templateIcon,
        })),
      ]);
      if (picked === 'save') {
        saveTransactionTemplate(name, fields);
        Alert.alert('テンプレートを保存しました');
        return;
      }
      const item = templates.find((template) => template.id === picked);
      if (!item) return;
      const action = await pickOne(item.name, [
        { id: 'apply', label: '入力欄に呼び出す', subtitle: '取引の内容を確認して登録', icon: templateIcon },
        { id: 'update', label: '現在の入力で更新', icon: { ios: 'pencil', android: 'edit' } },
        { id: 'delete', label: 'テンプレートを削除', destructive: true, icon: { ios: 'trash', android: 'delete' } },
      ]);
      if (action === 'apply') onApply(item.fields);
      if (action === 'update') {
        saveTransactionTemplate(name, fields, item.id);
        Alert.alert('テンプレートを更新しました');
      }
      if (action === 'delete') setPendingDeletion(item);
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
