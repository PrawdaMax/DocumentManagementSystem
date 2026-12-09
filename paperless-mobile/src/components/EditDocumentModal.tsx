import { useState } from 'react';
import { StyleSheet, Text, TextInput, View } from 'react-native';
import { DocumentDto, DocumentUpdateDto, errorMessage } from '@/api';
import { AppButton } from '@/components/AppButton';
import { Dialog } from '@/components/Dialog';
import { ErrorBox } from '@/components/ErrorBox';
import { FORM } from '@/theme';

interface EditDocumentModalProps {
    document: DocumentDto;
    onSave: (update: DocumentUpdateDto) => Promise<void>;
    onCancel: () => void;
}

export function EditDocumentModal({ document, onSave, onCancel }: EditDocumentModalProps) {
    const [title, setTitle] = useState(document.title);
    const [summary, setSummary] = useState(document.summary ?? '');
    const [content, setContent] = useState(document.content ?? '');
    const [error, setError] = useState<string | null>(null);

    async function save() {
        if (!title.trim()) {
            setError('Please enter a title.');
            return;
        }
        if (document.summary != null && !summary.trim()) {
            setError('Please enter a summary.');
            return;
        }
        try {
            await onSave({
                title: title.trim(),
                summary: summary.trim() || null,
                content: document.content == null ? null : content,
            });
        } catch (e) {
            setError(errorMessage(e));
        }
    }

    return (
        <Dialog
            title="Edit Document"
            onClose={onCancel}
            actions={
                <>
                    <AppButton title="Cancel" onPress={onCancel} />
                    <AppButton title="Save" variant="primary" onPress={save} />
                </>
            }
        >
            <ErrorBox text={error} />
            <View style={FORM.field}>
                <Text style={FORM.label}>Title *</Text>
                <TextInput style={FORM.input} value={title} onChangeText={setTitle} maxLength={255} />
            </View>
            {document.content != null && (
                <>
                    <View style={FORM.field}>
                        <Text style={FORM.label}>Summary</Text>
                        <TextInput
                            style={[FORM.input, styles.textArea]}
                            value={summary}
                            onChangeText={setSummary}
                            maxLength={10000}
                            multiline
                        />
                    </View>
                    <View style={FORM.field}>
                        <Text style={FORM.label}>Extracted Text</Text>
                        <TextInput
                            style={[FORM.input, styles.textArea]}
                            value={content}
                            onChangeText={setContent}
                            maxLength={1000000}
                            multiline
                        />
                    </View>
                </>
            )}
        </Dialog>
    );
}

const styles = StyleSheet.create({
    textArea: { minHeight: 80, maxHeight: 160, textAlignVertical: 'top' },
});
