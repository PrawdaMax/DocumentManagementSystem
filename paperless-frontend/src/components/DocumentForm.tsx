import { useState, type FormEvent } from 'react';
import type { DocumentDto, DocumentUpdateDto } from '../types';
import { Alert } from './Alert';

interface DocumentFormProps {
    doc: DocumentDto | null;
    onUpload?: (title: string, file: File) => Promise<void>;
    onSave?: (update: DocumentUpdateDto) => Promise<void>;
    onCancel: () => void;
}

const INPUT_STYLE = 'mt-1 w-full rounded-md border border-slate-300 px-3 py-2 text-sm font-normal text-slate-800';
const LABEL_STYLE = 'block text-xs font-semibold text-slate-600';

export function DocumentForm({ doc, onUpload, onSave, onCancel }: DocumentFormProps) {
    const [title, setTitle] = useState(doc?.title ?? '');
    const [summary, setSummary] = useState(doc?.summary ?? '');
    const [content, setContent] = useState(doc?.content ?? '');
    const [file, setFile] = useState<File | null>(null);
    const [error, setError] = useState('');

    async function handleSubmit(event: FormEvent) {
        event.preventDefault();
        setError('');
        try {
            if (doc) {
                if (onSave) {
                    await onSave({
                        title: title.trim(),
                        summary: summary.trim() || null,
                        content: doc.content == null ? null : content,
                    });
                }
            } else {
                if (!file) {
                    setError('Please select a PDF file.');
                    return;
                }
                if (onUpload) {
                    await onUpload(title.trim(), file);
                }
            }
        } catch (err) {
            setError((err as Error).message);
        }
    }

    return (
        <div className="fixed inset-0 flex items-center justify-center bg-slate-800/50 p-4">
            <form onSubmit={handleSubmit} className={`max-h-full w-full ${doc ? 'max-w-2xl' : 'max-w-md'} space-y-3 overflow-y-auto rounded-lg bg-white p-6 shadow-lg`}>
                <h3 className="text-lg font-bold">{doc ? 'Edit Document' : 'Upload Document'}</h3>
                <Alert text={error} />

                <label className={LABEL_STYLE}>
                    {doc ? 'Title *' : 'Title (optional)'}
                    <input
                        value={title}
                        onChange={e => setTitle(e.target.value)}
                        required={doc !== null}
                        maxLength={255}
                        placeholder={doc ? undefined : 'Default: file name'}
                        className={INPUT_STYLE}
                    />
                </label>

                {doc && doc.content != null && (
                    <>
                        <label className={LABEL_STYLE}>
                            Summary
                            <textarea
                                value={summary}
                                onChange={e => setSummary(e.target.value)}
                                required={doc.summary != null}
                                maxLength={10000}
                                rows={4}
                                className={INPUT_STYLE}
                            />
                        </label>
                        <label className={LABEL_STYLE}>
                            Extracted Text
                            <textarea
                                value={content}
                                onChange={e => setContent(e.target.value)}
                                maxLength={1000000}
                                rows={10}
                                className={INPUT_STYLE}
                            />
                        </label>
                    </>
                )}

                {!doc && (
                    <label className={LABEL_STYLE}>
                        PDF File *
                        <input
                            type="file"
                            accept=".pdf,application/pdf"
                            required
                            onChange={e => setFile(e.target.files?.[0] ?? null)}
                            className={INPUT_STYLE}
                        />
                    </label>
                )}

                <div className="flex justify-end gap-2 pt-2 text-sm">
                    <button type="button" onClick={onCancel} className="rounded-md border border-slate-300 px-4 py-2 font-semibold">
                        Cancel
                    </button>
                    <button type="submit" className="rounded-md bg-indigo-600 px-4 py-2 font-semibold text-white hover:bg-indigo-700">
                        {doc ? 'Save' : 'Upload'}
                    </button>
                </div>
            </form>
        </div>
    );
}