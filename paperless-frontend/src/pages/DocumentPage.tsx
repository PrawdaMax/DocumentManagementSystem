import { useCallback, useEffect, useState } from 'react';
import { Link, useNavigate, useParams } from 'react-router';
import * as api from '../api';
import { Alert } from '../components/Alert';
import { DocumentForm } from '../components/DocumentForm';
import { StatusBadge } from '../components/StatusBadge';
import { StatusChange } from '../components/StatusChange';
import { formatBytes, formatDate } from '../format';
import { STATUS } from '../status';
import { summaryState } from '../summary';
import type { DocumentDto, DocumentHistoryDto, DocumentStatus, DocumentUpdateDto } from '../types';
import { useAutoRefresh } from '../useAutoRefresh';

const HEADING_STYLE = 'mb-2 text-xs font-bold text-slate-400 uppercase';

export function DocumentPage() {
    const id = Number(useParams().id);
    const navigate = useNavigate();
    const [doc, setDoc] = useState<DocumentDto | null>(null);
    const [history, setHistory] = useState<DocumentHistoryDto[]>([]);
    const [formOpen, setFormOpen] = useState(false);
    const [error, setError] = useState('');
    const [retrying, setRetrying] = useState(false);

    // Dokument und Verlauf laden, sobald sich die ID in der URL ändert
    const loadDocument = useCallback(() => {
        api.getDocument(id).then(setDoc).catch(err => setError(err.message));
        api.getHistory(id).then(setHistory).catch(err => setError(err.message));
    }, [id]);

    useEffect(loadDocument, [loadDocument]);

    // Alle 10 Sekunden neu laden, solange OCR-Text oder Zusammenfassung fehlen alle 5 Sekunden
    const summary = doc ? summaryState(doc) : null;
    const ocrPending = summary === 'waiting-for-ocr';
    const processing = ocrPending || summary === 'pending';
    useAutoRefresh(loadDocument, processing ? 5000 : 10000);

    async function saveDocument(update: DocumentUpdateDto) {
        setDoc(await api.updateDocument(id, update));
        setFormOpen(false);
    }

    async function deleteDocument() {
        if (!window.confirm('Delete this document and its history?')) return;
        try {
            await api.deleteDocument(id);
            navigate('/');
        } catch (err) {
            setError((err as Error).message);
        }
    }

    async function retrySummary() {
        setRetrying(true);
        try {
            setDoc(await api.retrySummary(id));
            setHistory(await api.getHistory(id));
            setError('');
        } catch (err) {
            setError((err as Error).message);
        } finally {
            setRetrying(false);
        }
    }

    async function changeStatus(status: DocumentStatus, comment: string | null) {
        try {
            setDoc(await api.changeStatus(id, status, comment));
            setHistory(await api.getHistory(id));
            setError('');
        } catch (err) {
            setError((err as Error).message);
        }
    }

    return (
        <div className="space-y-4">
            <Link to="/" className="text-sm text-indigo-600 hover:underline">&larr; Back to documents</Link>
            <Alert text={error} />

            {doc && (
                <div className="space-y-4 rounded-lg bg-white p-5 shadow-sm">
                    <div className="flex items-start justify-between">
                        <div>
                            <h2 className="text-lg font-bold">{doc.title}</h2>
                            <p className="text-xs text-slate-400">Uploaded at {formatDate(doc.uploadedAt)}</p>
                        </div>
                        <div className="space-x-2 text-right text-sm">
                            <a
                                href={api.documentFileUrl(id)}
                                target="_blank"
                                rel="noreferrer"
                                className="inline-block rounded-md border border-slate-300 px-3 py-1.5 font-semibold"
                            >
                                Open PDF
                            </a>
                            {STATUS[doc.status].canEdit && (
                                <button onClick={() => setFormOpen(true)} className="rounded-md border border-slate-300 px-3 py-1.5 font-semibold">Edit</button>
                            )}
                            {STATUS[doc.status].canDelete && (
                                <button onClick={deleteDocument} className="rounded-md bg-rose-600 px-3 py-1.5 font-semibold text-white">Delete</button>
                            )}
                            {lockHint(doc.status) && (
                                <p className="mt-2 text-xs text-slate-400 italic">{lockHint(doc.status)}</p>
                            )}
                        </div>
                    </div>

                    <div className="space-y-1 rounded-md bg-slate-50 p-3 text-sm">
                        <p><b>File:</b> {doc.fileName ?? 'N/A'}</p>
                        <p><b>Type:</b> {doc.contentType ?? 'N/A'}</p>
                        <p><b>Size:</b> {formatBytes(doc.fileSize)}</p>
                        <p><b>Status:</b> <StatusBadge status={doc.status} /></p>
                    </div>

                    {summary !== 'unavailable' && (
                        <section>
                            <h3 className={HEADING_STYLE}>Summary</h3>
                            {summary === 'waiting-for-ocr' && (
                                <p className="text-sm text-slate-500 italic">The summary is created after text recognition.</p>
                            )}
                            {summary === 'ocr-failed' && (
                                <p className="text-sm text-slate-500 italic">No summary, because text recognition failed.</p>
                            )}
                            {summary === 'pending' && (
                                <p className="text-sm text-slate-500 italic">Summary is being generated…</p>
                            )}
                            {summary === 'done' && (
                                <p className="rounded-md bg-indigo-50 p-3 text-sm whitespace-pre-wrap">{doc.summary}</p>
                            )}
                            {summary === 'failed' && (
                                <div className="flex items-start justify-between gap-4 rounded-md bg-rose-50 p-3 text-sm text-rose-800">
                                    <p>Summary could not be generated: {doc.summaryError}</p>
                                    {STATUS[doc.status].canEdit && (
                                        <button
                                            onClick={retrySummary}
                                            disabled={retrying}
                                            className="shrink-0 rounded-md bg-rose-600 px-3 py-1.5 font-semibold text-white disabled:opacity-50"
                                        >
                                            Retry summary
                                        </button>
                                    )}
                                </div>
                            )}
                        </section>
                    )}

                    <section>
                        <h3 className={HEADING_STYLE}>Extracted Text</h3>
                        {ocrPending ? (
                            <p className="text-sm text-slate-500 italic">
                                Text recognition is still running. This section updates automatically.
                            </p>
                        ) : summary === 'ocr-failed' ? (
                            <p className="rounded-md bg-rose-50 p-3 text-sm text-rose-800">
                                Text recognition failed: {doc.ocrError}
                            </p>
                        ) : doc.content?.trim() === '' ? (
                            <p className="text-sm text-slate-500 italic">No text was found in this document.</p>
                        ) : (
                            <pre className="max-h-96 overflow-auto rounded-md bg-slate-50 p-3 font-sans text-sm whitespace-pre-wrap">
                                {doc.content}
                            </pre>
                        )}
                    </section>

                    <section>
                        <h3 className={HEADING_STYLE}>Change Status</h3>
                        <StatusChange status={doc.status} onChange={changeStatus} />
                    </section>

                    <section>
                        <h3 className={HEADING_STYLE}>History</h3>
                        <ul className="space-y-3 text-xs">
                            {history.map(entry => (
                                <li key={entry.id} className="border-l-2 border-indigo-200 pl-3">
                                    <div className="flex justify-between">
                                        <span>
                                            <b>{STATUS[entry.status].label}</b>
                                            {entry.changedBy && <span className="text-slate-500"> by {entry.changedBy}</span>}
                                        </span>
                                        <span className="text-slate-400">{formatDate(entry.changedAt)}</span>
                                    </div>
                                    {entry.comment && <p className="text-slate-600 italic">{entry.comment}</p>}
                                </li>
                            ))}
                        </ul>
                    </section>
                </div>
                )}

            {doc && formOpen && <DocumentForm doc={doc} onSave={saveDocument} onCancel={() => setFormOpen(false)} />}
        </div>
    );
}

function lockHint(status: DocumentStatus) {
    if (status === 'PROCESSING') return 'Text recognition and summary are running, then the status changes to In Review.';
    if (!STATUS[status].canEdit) return 'Archived documents are read-only.';
    if (!STATUS[status].canDelete) return 'Only received or rejected documents can be deleted.';
    return null;
}
