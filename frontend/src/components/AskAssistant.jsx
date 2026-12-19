import { useEffect, useState } from "react";
import axios from "axios";
import { API_URL } from "../api";
import { orderSources, splitCitations } from "./citations";

const EXAMPLES = [
    "Which library should I use to parse JSON in Java?",
    "What's a good tool for watching Kubernetes deployments?",
];

function errorMessage(error) {
    const status = error.response?.status;
    if (status === 429) return "The assistant is busy. Please try again in a minute.";
    if (status === 400) return "Please ask a question of up to 500 characters.";
    if (status === 503) return "The assistant is not available right now.";
    return "The assistant could not answer right now. Please try again.";
}

function AskAssistant() {

    const [status, setStatus] = useState(null);
    const [question, setQuestion] = useState("");
    const [result, setResult] = useState(null);
    const [loading, setLoading] = useState(false);
    const [error, setError] = useState("");

    useEffect(() => {
        axios.get(`${API_URL}/api/assistant/status`)
            .then((response) => setStatus(response.data))
            .catch(() => setStatus({ enabled: false }));
    }, []);

    // Hidden entirely when the server has no API keys for the assistant.
    if (!status?.enabled) return null;

    const runAsk = async (raw) => {
        const text = raw.trim();
        if (!text || loading) return;

        setLoading(true);
        setError("");
        setResult(null);
        try {
            const response = await axios.post(`${API_URL}/api/assistant/ask`, { question: text });
            setResult(response.data);
        } catch (err) {
            console.error(err);
            setError(errorMessage(err));
        } finally {
            setLoading(false);
        }
    };

    const onSubmit = (event) => {
        event.preventDefault();
        runAsk(question);
    };

    const pickExample = (text) => {
        setQuestion(text);
        runAsk(text);
    };

    return (
        <section aria-labelledby="assistant-heading" className="mx-auto mt-16 max-w-3xl">
            <div className="rounded-2xl border border-zinc-200 bg-white p-6 shadow-sm dark:border-zinc-800 dark:bg-zinc-900">
                <div className="flex items-center gap-2">
                    <span className="rounded-full bg-indigo-50 px-2.5 py-0.5 text-xs font-semibold text-indigo-700 ring-1 ring-indigo-200 ring-inset dark:bg-indigo-500/10 dark:text-indigo-300 dark:ring-indigo-500/30">
                        AI
                    </span>
                    <h2 id="assistant-heading" className="text-lg font-semibold">Ask about repositories</h2>
                </div>
                <p className="mt-1 text-sm text-zinc-600 dark:text-zinc-400">
                    Answers come from repository READMEs, with links to every source.
                </p>

                <form onSubmit={onSubmit} className="mt-4">
                    <div className="rounded-xl border border-zinc-200 bg-zinc-50 p-2 transition focus-within:border-indigo-400 focus-within:ring-4 focus-within:ring-indigo-500/10 dark:border-zinc-800 dark:bg-zinc-950 dark:focus-within:border-indigo-500">
                        <textarea
                            rows={2}
                            placeholder={EXAMPLES[0]}
                            aria-label="Question for the assistant"
                            maxLength={500}
                            value={question}
                            onChange={(e) => setQuestion(e.target.value)}
                            onKeyDown={(e) => {
                                if (e.key === "Enter" && !e.shiftKey) onSubmit(e);
                            }}
                            className="block w-full resize-none bg-transparent px-2 py-1.5 text-sm text-zinc-900 outline-none placeholder:text-zinc-400 dark:text-zinc-100 dark:placeholder:text-zinc-500"
                        />
                        <div className="flex items-center justify-between gap-2 px-1 pt-1">
                            <span className="text-xs text-zinc-400 dark:text-zinc-500">Enter to ask · Shift+Enter for a new line</span>
                            <button
                                type="submit"
                                disabled={loading || !question.trim()}
                                className="inline-flex items-center gap-2 rounded-lg bg-indigo-600 px-4 py-2 text-sm font-semibold text-white shadow-sm transition hover:bg-indigo-500 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
                            >
                                {loading && (
                                    <span className="h-4 w-4 animate-spin rounded-full border-2 border-white/40 border-t-white" aria-hidden="true" />
                                )}
                                {loading ? "Thinking" : "Ask"}
                            </button>
                        </div>
                    </div>
                </form>

                {!result && !loading && (
                    <div className="mt-3 flex flex-wrap gap-2">
                        {EXAMPLES.map((text) => (
                            <button
                                key={text}
                                type="button"
                                onClick={() => pickExample(text)}
                                className="rounded-full border border-zinc-200 bg-white px-3 py-1 text-xs font-medium text-zinc-600 transition hover:border-indigo-300 hover:text-indigo-600 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-400 dark:hover:border-indigo-500/50 dark:hover:text-indigo-400"
                            >
                                {text}
                            </button>
                        ))}
                    </div>
                )}

                <div aria-live="polite">
                    {error && (
                        <p role="alert" className="mt-4 rounded-xl border border-red-200 bg-red-50 p-3 text-sm text-red-700 dark:border-red-500/30 dark:bg-red-500/10 dark:text-red-300">
                            {error}
                        </p>
                    )}

                    {loading && (
                        <div className="mt-5 animate-pulse space-y-2">
                            <div className="h-3 w-full rounded bg-zinc-100 dark:bg-zinc-800/70" />
                            <div className="h-3 w-5/6 rounded bg-zinc-100 dark:bg-zinc-800/70" />
                            <div className="h-3 w-2/3 rounded bg-zinc-100 dark:bg-zinc-800/70" />
                        </div>
                    )}

                    {result && (
                        <div className="mt-5">
                            <p className="whitespace-pre-wrap text-sm leading-relaxed text-zinc-800 dark:text-zinc-200">
                                {splitCitations(result.answer, result.sources).map((part, i) => part.source
                                    ? (
                                        <a
                                            key={i}
                                            href={part.source.url}
                                            target="_blank"
                                            rel="noreferrer"
                                            title={part.source.repository}
                                            className="mx-0.5 align-super text-[0.7em] font-semibold text-indigo-600 hover:underline dark:text-indigo-400"
                                        >
                                            [{part.source.number}]
                                        </a>
                                    )
                                    : <span key={i}>{part.text}</span>)}
                            </p>

                            {result.sources.length > 0 && (
                                <>
                                    <h3 className="mt-5 text-xs font-semibold tracking-wide text-zinc-500 uppercase dark:text-zinc-400">
                                        Sources
                                    </h3>
                                    <ol className="mt-2 space-y-2">
                                        {orderSources(result.sources).map((source) => (
                                            <li
                                                key={source.number}
                                                className={`rounded-xl border border-zinc-200 p-3 dark:border-zinc-800 ${source.cited ? "" : "opacity-70"}`}
                                            >
                                                <div className="flex flex-wrap items-center gap-x-2 text-sm">
                                                    <span className="font-semibold text-indigo-600 dark:text-indigo-400">[{source.number}]</span>
                                                    <a
                                                        href={source.url}
                                                        target="_blank"
                                                        rel="noreferrer"
                                                        className="font-medium text-zinc-900 hover:text-indigo-600 dark:text-zinc-100 dark:hover:text-indigo-400"
                                                    >
                                                        {source.repository}
                                                    </a>
                                                    {source.stars != null && (
                                                        <span className="text-xs text-zinc-500 dark:text-zinc-400">★ {source.stars.toLocaleString()}</span>
                                                    )}
                                                    {!source.cited && (
                                                        <span className="text-xs text-zinc-500 dark:text-zinc-400">· related</span>
                                                    )}
                                                </div>
                                                <p className="mt-1 line-clamp-2 text-xs text-zinc-600 dark:text-zinc-400">{source.excerpt}</p>
                                            </li>
                                        ))}
                                    </ol>
                                </>
                            )}
                        </div>
                    )}
                </div>
            </div>
        </section>
    );
}

export default AskAssistant;
