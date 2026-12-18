import { useState } from "react";
import axios from "axios";

const API_URL = (import.meta.env.VITE_API_URL ?? "https://reposense-1.onrender.com").replace(/\/$/, "");

const SUGGESTIONS = ["Python", "JavaScript", "TypeScript", "Rust", "Go", "Java", "React", "Machine learning"];

// GitHub's colors for common languages; anything else gets a neutral dot.
const LANGUAGE_COLORS = {
    JavaScript: "#f1e05a", TypeScript: "#3178c6", Python: "#3572A5", Java: "#b07219",
    Go: "#00ADD8", Rust: "#dea584", C: "#555555", "C++": "#f34b7d", "C#": "#178600",
    Ruby: "#701516", PHP: "#4F5D95", Swift: "#F05138", Kotlin: "#A97BFF", Dart: "#00B4AB",
    HTML: "#e34c26", CSS: "#663399", Shell: "#89e051", Vue: "#41b883", Scala: "#c22d40",
    "Jupyter Notebook": "#DA5B0B", Lua: "#000080", Haskell: "#5e5086", Elixir: "#6e4a7e",
    R: "#198CE7", Zig: "#ec915c", Svelte: "#ff3e00", "Objective-C": "#438eff", Perl: "#0298c3",
};

const SOURCE_LABELS = { cache: "cache", database: "database", github: "GitHub" };

const compact = new Intl.NumberFormat("en", { notation: "compact", maximumFractionDigits: 1 });
const relative = new Intl.RelativeTimeFormat("en", { numeric: "auto" });

function errorMessage(error) {
    // No response at all: the backend is down, asleep, or blocked by CORS.
    if (!error.response) {
        return "Could not reach the RepoSense server. It may be waking up, which can take up to a minute. Please try again shortly.";
    }
    const status = error.response.status;
    // Our backend explains GitHub rate limits in the body; a bare 503 comes from the host.
    if (status === 503 && /rate limit/i.test(error.response.data?.detail ?? "")) {
        return "GitHub's rate limit was reached. Please try again in a minute.";
    }
    if (status === 502 || status === 503 || status === 504) {
        return "The RepoSense server is unavailable right now. Please try again shortly.";
    }
    if (status === 400) return "Please enter a valid search term.";
    return "Something went wrong while searching. Please try again.";
}

// Reads the backend's Server-Timing header, e.g. search;desc="cache";dur=0.412
function parseServerTiming(header) {
    const match = /desc="?([\w-]+)"?;dur=([\d.]+)/.exec(header ?? "");
    return match ? { source: match[1], ms: Number(match[2]) } : null;
}

function formatMs(ms) {
    return ms < 1 ? `${ms.toFixed(2)} ms` : `${Math.round(ms)} ms`;
}

function timeAgo(iso) {
    if (!iso) return null;
    const seconds = (new Date(iso).getTime() - Date.now()) / 1000;
    const units = [["year", 31536000], ["month", 2592000], ["week", 604800], ["day", 86400], ["hour", 3600], ["minute", 60]];
    for (const [unit, size] of units) {
        if (Math.abs(seconds) >= size) return relative.format(Math.round(seconds / size), unit);
    }
    return "just now";
}

function Icon({ path, className = "h-4 w-4" }) {
    return (
        <svg className={className} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
            {path}
        </svg>
    );
}

const icons = {
    search: <><circle cx="11" cy="11" r="7" /><path d="m21 21-4.3-4.3" /></>,
    star: <path d="M12 2l3.09 6.26L22 9.27l-5 4.87 1.18 6.88L12 17.77l-6.18 3.25L7 14.14 2 9.27l6.91-1.01L12 2z" />,
    fork: <><circle cx="6" cy="5" r="2" /><circle cx="18" cy="5" r="2" /><circle cx="12" cy="19" r="2" /><path d="M6 7v2a3 3 0 0 0 3 3h6a3 3 0 0 0 3-3V7M12 12v5" /></>,
    clock: <><circle cx="12" cy="12" r="9" /><path d="M12 7v5l3 2" /></>,
    external: <><path d="M14 4h6v6M20 4l-9 9" /><path d="M19 14v5a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1h5" /></>,
    alert: <><circle cx="12" cy="12" r="9" /><path d="M12 8v4M12 16h.01" /></>,
    inbox: <><path d="M22 12h-6l-2 3h-4l-2-3H2" /><path d="M5.45 5.11 2 12v6a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-6l-3.45-6.89A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11z" /></>,
};

function RepoCard({ repo }) {
    const name = `${repo.owner}/${repo.repoName}`;
    const updated = timeAgo(repo.pushedAt);

    return (
        <article className="group flex flex-col rounded-xl border border-zinc-200 bg-white p-5 shadow-sm transition hover:-translate-y-0.5 hover:border-indigo-300 hover:shadow-md dark:border-zinc-800 dark:bg-zinc-900 dark:hover:border-indigo-500/50">
            <div className="flex items-start justify-between gap-3">
                <h3 className="min-w-0 text-base font-semibold">
                    {repo.htmlUrl ? (
                        <a
                            href={repo.htmlUrl}
                            target="_blank"
                            rel="noreferrer"
                            className="flex items-center gap-1.5 rounded text-zinc-900 hover:text-indigo-600 focus-visible:outline-2 focus-visible:outline-indigo-500 dark:text-zinc-100 dark:hover:text-indigo-400"
                        >
                            <span className="truncate">
                                <span className="font-normal text-zinc-500 dark:text-zinc-400">{repo.owner}/</span>
                                {repo.repoName}
                            </span>
                            <Icon path={icons.external} className="h-3.5 w-3.5 shrink-0 opacity-0 transition group-hover:opacity-60" />
                        </a>
                    ) : (
                        <span className="truncate">{name}</span>
                    )}
                </h3>
                {repo.score != null && (
                    <span
                        title="RepoSense score: popularity + recent activity"
                        className="shrink-0 rounded-full bg-indigo-50 px-2.5 py-0.5 text-xs font-semibold text-indigo-700 ring-1 ring-indigo-200 ring-inset dark:bg-indigo-500/10 dark:text-indigo-300 dark:ring-indigo-500/30"
                    >
                        {repo.score.toFixed(1)}
                    </span>
                )}
            </div>

            <p className="mt-2 line-clamp-2 flex-1 text-sm leading-relaxed text-zinc-600 dark:text-zinc-400">
                {repo.description || <span className="italic text-zinc-400 dark:text-zinc-500">No description provided.</span>}
            </p>

            <div className="mt-4 flex flex-wrap items-center gap-x-4 gap-y-2 text-xs text-zinc-500 dark:text-zinc-400">
                {repo.language && (
                    <span className="flex items-center gap-1.5">
                        <span
                            className="h-2.5 w-2.5 rounded-full ring-1 ring-black/10 dark:ring-white/10"
                            style={{ backgroundColor: LANGUAGE_COLORS[repo.language] ?? "#a1a1aa" }}
                        />
                        {repo.language}
                    </span>
                )}
                <span className="flex items-center gap-1" title={`${repo.stars ?? 0} stars`}>
                    <Icon path={icons.star} className="h-3.5 w-3.5" />
                    {compact.format(repo.stars ?? 0)}
                </span>
                <span className="flex items-center gap-1" title={`${repo.forks ?? 0} forks`}>
                    <Icon path={icons.fork} className="h-3.5 w-3.5" />
                    {compact.format(repo.forks ?? 0)}
                </span>
                {updated && (
                    <span className="flex items-center gap-1">
                        <Icon path={icons.clock} className="h-3.5 w-3.5" />
                        Updated {updated}
                    </span>
                )}
            </div>
        </article>
    );
}

function SkeletonCard() {
    return (
        <div className="animate-pulse rounded-xl border border-zinc-200 bg-white p-5 dark:border-zinc-800 dark:bg-zinc-900">
            <div className="h-4 w-2/3 rounded bg-zinc-200 dark:bg-zinc-800" />
            <div className="mt-4 h-3 w-full rounded bg-zinc-100 dark:bg-zinc-800/70" />
            <div className="mt-2 h-3 w-4/5 rounded bg-zinc-100 dark:bg-zinc-800/70" />
            <div className="mt-5 flex gap-3">
                <div className="h-3 w-16 rounded bg-zinc-100 dark:bg-zinc-800/70" />
                <div className="h-3 w-10 rounded bg-zinc-100 dark:bg-zinc-800/70" />
                <div className="h-3 w-10 rounded bg-zinc-100 dark:bg-zinc-800/70" />
            </div>
        </div>
    );
}

function SearchRepositories() {

    const [query, setQuery] = useState("");
    const [repositories, setRepositories] = useState([]);
    const [loading, setLoading] = useState(false);
    const [error, setError] = useState("");
    const [searchedFor, setSearchedFor] = useState("");
    const [timing, setTiming] = useState(null);

    const runSearch = async (raw) => {
        const keyword = raw.trim();
        if (!keyword || loading) return;

        setLoading(true);
        setError("");
        setTiming(null);

        try {
            // Cache-first endpoint: memory cache -> Postgres full-text search -> GitHub.
            const response = await axios.get(`${API_URL}/api/repositories/search`, {
                params: { keyword },
            });
            setRepositories(response.data);
            setTiming(parseServerTiming(response.headers["server-timing"]));
        } catch (err) {
            console.error(err);
            setRepositories([]);
            setError(errorMessage(err));
        } finally {
            setLoading(false);
            setSearchedFor(keyword);
        }
    };

    const onSubmit = (event) => {
        event.preventDefault();
        runSearch(query);
    };

    const pickSuggestion = (term) => {
        setQuery(term);
        runSearch(term);
    };

    const hasSearched = searchedFor !== "";

    return (
        <section>
            <div className={`mx-auto max-w-2xl text-center transition-all duration-300 ${hasSearched ? "pt-6" : "pt-16 sm:pt-24"}`}>
                <h1 className="text-4xl font-bold tracking-tight sm:text-5xl">
                    Find the best{" "}
                    <span className="bg-gradient-to-r from-indigo-500 to-violet-500 bg-clip-text text-transparent">
                        GitHub repos
                    </span>
                </h1>
                <p className="mt-4 text-base text-zinc-600 sm:text-lg dark:text-zinc-400">
                    Search by language, topic or name. Results are ranked by stars, forks and recent activity.
                </p>

                <form onSubmit={onSubmit} className="mt-8" role="search">
                    <div className="flex items-center gap-2 rounded-2xl border border-zinc-200 bg-white p-2 shadow-sm transition focus-within:border-indigo-400 focus-within:ring-4 focus-within:ring-indigo-500/10 dark:border-zinc-800 dark:bg-zinc-900 dark:focus-within:border-indigo-500">
                        <Icon path={icons.search} className="ml-2 h-5 w-5 shrink-0 text-zinc-400" />
                        <input
                            type="text"
                            placeholder="Try “python”, “react” or “machine learning”"
                            aria-label="Search repositories"
                            maxLength={256}
                            value={query}
                            onChange={(e) => setQuery(e.target.value)}
                            className="min-w-0 flex-1 bg-transparent px-1 py-2 text-base text-zinc-900 outline-none placeholder:text-zinc-400 dark:text-zinc-100 dark:placeholder:text-zinc-500"
                        />
                        <button
                            type="submit"
                            disabled={loading || !query.trim()}
                            className="inline-flex shrink-0 items-center gap-2 rounded-xl bg-indigo-600 px-5 py-2.5 text-sm font-semibold text-white shadow-sm transition hover:bg-indigo-500 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-indigo-500 disabled:cursor-not-allowed disabled:opacity-50"
                        >
                            {loading && (
                                <span className="h-4 w-4 animate-spin rounded-full border-2 border-white/40 border-t-white" aria-hidden="true" />
                            )}
                            {loading ? "Searching" : "Search"}
                        </button>
                    </div>
                </form>

                <div className="mt-4 flex flex-wrap justify-center gap-2">
                    {SUGGESTIONS.map((term) => (
                        <button
                            key={term}
                            type="button"
                            onClick={() => pickSuggestion(term)}
                            disabled={loading}
                            className="rounded-full border border-zinc-200 bg-white px-3 py-1 text-xs font-medium text-zinc-600 transition hover:border-indigo-300 hover:text-indigo-600 disabled:opacity-50 dark:border-zinc-800 dark:bg-zinc-900 dark:text-zinc-400 dark:hover:border-indigo-500/50 dark:hover:text-indigo-400"
                        >
                            {term}
                        </button>
                    ))}
                </div>
            </div>

            <div className="mt-12" aria-live="polite">
                {error && (
                    <div role="alert" className="mx-auto flex max-w-2xl items-start gap-3 rounded-xl border border-red-200 bg-red-50 p-4 text-sm text-red-700 dark:border-red-500/30 dark:bg-red-500/10 dark:text-red-300">
                        <Icon path={icons.alert} className="mt-0.5 h-5 w-5 shrink-0" />
                        <p>{error}</p>
                    </div>
                )}

                {loading && (
                    <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
                        {Array.from({ length: 6 }, (_, i) => <SkeletonCard key={i} />)}
                    </div>
                )}

                {!loading && !error && hasSearched && repositories.length === 0 && (
                    <div className="mx-auto flex max-w-md flex-col items-center rounded-xl border border-dashed border-zinc-300 p-10 text-center dark:border-zinc-700">
                        <Icon path={icons.inbox} className="h-8 w-8 text-zinc-400" />
                        <p className="mt-3 font-medium">No repositories found for “{searchedFor}”</p>
                        <p className="mt-1 text-sm text-zinc-500 dark:text-zinc-400">Try a different keyword or a broader topic.</p>
                    </div>
                )}

                {!loading && repositories.length > 0 && (
                    <>
                        <div className="mb-4 flex flex-wrap items-baseline justify-between gap-2">
                            <h2 className="text-lg font-semibold">
                                Results for “{searchedFor}”
                            </h2>
                            <p className="text-sm text-zinc-500 dark:text-zinc-400">
                                {repositories.length} repositories
                                {timing && <> · from {SOURCE_LABELS[timing.source] ?? timing.source} in {formatMs(timing.ms)}</>}
                            </p>
                        </div>
                        <div className="grid gap-4 sm:grid-cols-2 lg:grid-cols-3">
                            {repositories.map((repo) => (
                                <RepoCard key={repo.id ?? `${repo.owner}/${repo.repoName}`} repo={repo} />
                            ))}
                        </div>
                    </>
                )}
            </div>
        </section>
    );
}

export default SearchRepositories;
