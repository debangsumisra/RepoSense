import { useState } from "react";
import axios from "axios";

const API_URL = (import.meta.env.VITE_API_URL ?? "https://reposense-1.onrender.com").replace(/\/$/, "");

function errorMessage(error) {
    const status = error.response?.status;
    if (status === 503) return "GitHub's rate limit was reached. Please try again in a minute.";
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

const SOURCE_LABELS = { cache: "cache", database: "database", github: "GitHub" };

function SearchRepositories() {

    const [query, setQuery] = useState("");
    const [repositories, setRepositories] = useState([]);
    const [loading, setLoading] = useState(false);
    const [error, setError] = useState("");
    const [searched, setSearched] = useState(false);
    const [timing, setTiming] = useState(null);

    const searchRepositories = async (event) => {
        event.preventDefault();
        const keyword = query.trim();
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
            setSearched(true);
        }
    };

    return (
        <div style={{ padding: "20px" }}>

            <h1>RepoSense</h1>

            <form onSubmit={searchRepositories}>
                <input
                    type="text"
                    placeholder="Search repositories..."
                    aria-label="Search repositories"
                    maxLength={256}
                    value={query}
                    onChange={(e) => setQuery(e.target.value)}
                />

                <button type="submit" disabled={loading || !query.trim()}>
                    {loading ? "Searching..." : "Search"}
                </button>
            </form>

            {error && <p role="alert" style={{ color: "crimson" }}>{error}</p>}

            {timing && !loading && (
                <p style={{ color: "gray", fontSize: "0.9em" }}>
                    {repositories.length} results · served from {SOURCE_LABELS[timing.source] ?? timing.source} in {formatMs(timing.ms)}
                </p>
            )}

            {searched && !loading && !error && repositories.length === 0 && (
                <p>No repositories found.</p>
            )}

            <div>

                {repositories.map((repo) => (

                    <div
                        key={repo.id ?? `${repo.owner}/${repo.repoName}`}
                        style={{
                            border: "1px solid gray",
                            marginTop: "10px",
                            padding: "10px"
                        }}
                    >

                        <h3>
                            {repo.htmlUrl
                                ? <a href={repo.htmlUrl} target="_blank" rel="noreferrer">{repo.owner}/{repo.repoName}</a>
                                : `${repo.owner}/${repo.repoName}`}
                        </h3>

                        <p>{repo.description}</p>

                        <p>Language: {repo.language ?? "Unknown"}</p>

                        <p>
                            Stars: {repo.stars ?? 0} · Forks: {repo.forks ?? 0} · Score: {repo.score ?? "-"}
                        </p>

                    </div>
                ))}
            </div>
        </div>
    );
}

export default SearchRepositories;
