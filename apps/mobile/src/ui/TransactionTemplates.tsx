import { useRef, useState } from 'react';
import { Alert, KeyboardAvoidingView, Modal, Platform, Pressable, Text, TextInput, View } from 'react-native';
import { formatJPY } from '@dmm/core/utils/format';
import { pickOne, type PickOption } from '@/lib/pick';
import { usePalette } from '@/lib/theme';
import {
  createTransactionTemplateFolder, deleteTransactionTemplate, deleteTransactionTemplateFolder,
  moveTransactionTemplate, readTransactionTemplateLibrary, saveTransactionTemplate,
  transactionTemplateFolderNameLimit, type TransactionTemplateFields,
} from '@/lib/transactionTemplates';
import { DeleteDialog } from './DeleteDialog';
import { Group, Row } from './kit';

const typeLabels = { income: '収入', expense: '支出', transfer: '振替' };
const templateIcon = { ios: 'doc.on.doc', android: 'content_copy' } as const;
const addIcon = { ios: 'plus', android: 'add' } as const;
const folderIcon = { ios: 'folder', android: 'folder' } as const;
const deleteIcon = { ios: 'trash', android: 'delete' } as const;

const unfiled = 'unfiled';

function templateChoices({ templates, folders }: ReturnType<typeof readTransactionTemplateLibrary>) {
  const folderNames = new Map(folders.map(({ id, name }) => [id, name]));
  return templates.map<PickOption>((item) => {
    const details = item.fields.amount ? `${typeLabels[item.fields.type]} · ${formatJPY(Number(item.fields.amount))}` :
      typeLabels[item.fields.type];
    const location = item.folderId ? folderNames.get(item.folderId) : undefined;
    return { id: item.id, label: item.name, subtitle: location ? `${location} · ${details}` : details, icon: templateIcon };
  });
}

function templatePickerOptions(library: ReturnType<typeof readTransactionTemplateLibrary>): PickOption[] {
  const { templates, folders } = library;
  const choices = templateChoices(library);
  const grouped = new Map<string, PickOption[]>();
  for (const [index, { folderId }] of templates.entries()) {
    const id = folderId ?? unfiled;
    const group = grouped.get(id) ?? [];
    group.push({ ...choices[index], draggable: !!folders.length });
    grouped.set(id, group);
  }
  const loose = grouped.get(unfiled) ?? [];
  return [
    ...(folders.length ? [
      { id: unfiled, label: 'フォルダなし', icon: templateIcon, children: loose, alwaysExpanded: true },
      ...folders.map(({ id, name }) => ({ id, label: name, icon: folderIcon, children: grouped.get(id) ?? [] })),
    ] : loose),
    { id: 'save', label: '現在の入力をテンプレートに保存', icon: addIcon, reorderable: false },
    { id: 'organize', label: 'テンプレートを整理', icon: folderIcon, reorderable: false },
  ];
}

export function TransactionTemplates({ fields, name, onApply }: {
  fields: TransactionTemplateFields;
  name: string;
  onApply: (fields: TransactionTemplateFields) => void;
}) {
  const picking = useRef(false);
  const [pendingDeletion, setPendingDeletion] = useState<{ id: string; name: string; folder: boolean }>();
  const [creatingFolder, setCreatingFolder] = useState(false);

  const open = async () => {
    if (picking.current) return;
    picking.current = true;
    try {
      const library = readTransactionTemplateLibrary();
      const picked = await pickOne('取引テンプレート', templatePickerOptions(library),
        library.folders.length ? {
          onDrop: (id, target) => {
            try {
              const item = readTransactionTemplateLibrary().templates.find((template) => template.id === id);
              const destination = target === unfiled ? undefined : target;
              if (!item || item.folderId === destination) return null;
              moveTransactionTemplate(id, destination);
              return templatePickerOptions(readTransactionTemplateLibrary());
            } catch {
              Alert.alert('テンプレートを移動できませんでした');
              return null;
            }
          },
        } : undefined);
      if (!picked) return;
      const current = readTransactionTemplateLibrary();
      const { templates, folders } = current;
      const options = templateChoices(current);
      if (picked === 'save') {
        const destination = options.length ? await pickOne('テンプレートの保存先', [
          { id: 'new', label: '新しいテンプレートとして保存', icon: addIcon, reorderable: false },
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
      if (picked === 'organize') {
        const actions: PickOption[] = [{ id: 'create-folder', label: 'フォルダを作成', icon: addIcon }];
        if (options.length) actions.push({ id: 'delete-template', label: 'テンプレートを削除', icon: deleteIcon });
        if (folders.length) actions.push({ id: 'delete-folder', label: 'フォルダを削除', icon: deleteIcon });
        const action = await pickOne('テンプレートを整理', actions);
        if (action === 'create-folder') setCreatingFolder(true);
        if (action === 'delete-template' || action === 'delete-folder') {
          const folder = action === 'delete-folder';
          const choices = folder ? folders : templates;
          const folderOptions = folders.map<PickOption>(({ id, name }) => ({ id, label: name, icon: folderIcon }));
          const id = await pickOne(folder ? '削除するフォルダ' : '削除するテンプレート', folder ? folderOptions : options);
          const item = choices.find((choice) => choice.id === id);
          if (item) setPendingDeletion({ ...item, folder });
        }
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
      {creatingFolder ? <CreateFolderDialog onClose={() => setCreatingFolder(false)} /> : null}
      <DeleteDialog visible={!!pendingDeletion} title={pendingDeletion?.name}
        heading={pendingDeletion?.folder ? 'フォルダを削除しますか？' : 'テンプレートを削除しますか？'}
        description={pendingDeletion?.folder ? '中のテンプレートは一覧に戻ります。' : undefined}
        onCancel={() => setPendingDeletion(undefined)} onDelete={() => {
          if (!pendingDeletion) return;
          try {
            if (pendingDeletion.folder) deleteTransactionTemplateFolder(pendingDeletion.id);
            else deleteTransactionTemplate(pendingDeletion.id);
            setPendingDeletion(undefined);
          } catch {
            Alert.alert('削除できませんでした');
          }
        }} />
    </>
  );
}

function CreateFolderDialog({ onClose }: { onClose: () => void }) {
  const p = usePalette();
  const [name, setName] = useState('');
  const [error, setError] = useState('');
  const create = () => {
    if (!name.trim()) return;
    try {
      createTransactionTemplateFolder(name);
      onClose();
    } catch {
      setError('フォルダを作成できませんでした。別の名前を入力してください。');
    }
  };
  return (
    <Modal transparent visible animationType="fade" onRequestClose={onClose}>
      <KeyboardAvoidingView behavior={Platform.OS === 'ios' ? 'padding' : 'height'}
        style={{ flex: 1, alignItems: 'center', justifyContent: 'center', backgroundColor: 'rgba(0,0,0,0.42)' }}>
        <Pressable accessible={false} onPress={onClose} style={{ position: 'absolute', inset: 0 }} />
        <View accessibilityViewIsModal style={{ width: '92%', maxWidth: 340, padding: 20, gap: 12,
          borderRadius: 16, borderWidth: 1, borderColor: p.outline, backgroundColor: p.card }}>
          <Text accessibilityRole="header" style={{ color: p.text, fontSize: 18, fontWeight: '700' }}>フォルダを作成</Text>
          <TextInput accessibilityLabel="フォルダ名" placeholder="フォルダ名" placeholderTextColor={p.textSecondary}
            value={name} onChangeText={(text) => { setName(text); setError(''); }} autoFocus
            maxLength={transactionTemplateFolderNameLimit} returnKeyType="done" onSubmitEditing={create}
            style={{ color: p.text, backgroundColor: p.fill, minHeight: 48, paddingHorizontal: 12, borderRadius: 10 }} />
          {error ? <Text accessibilityLiveRegion="polite" style={{ color: p.danger }}>{error}</Text> : null}
          <View style={{ flexDirection: 'row', justifyContent: 'flex-end', gap: 16 }}>
            <Pressable accessibilityRole="button" onPress={onClose} style={{ minHeight: 44, justifyContent: 'center' }}>
              <Text style={{ color: p.textSecondary }}>キャンセル</Text>
            </Pressable>
            <Pressable accessibilityRole="button" disabled={!name.trim()} onPress={create}
              style={{ minHeight: 44, minWidth: 64, justifyContent: 'center', alignItems: 'center' }}>
              <Text style={{ color: name.trim() ? p.tint : p.textSecondary, fontWeight: '700' }}>作成</Text>
            </Pressable>
          </View>
        </View>
      </KeyboardAvoidingView>
    </Modal>
  );
}
