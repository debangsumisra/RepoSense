#!/usr/bin/env node
// Measures RepoSense search latency by the layer that answered (cache, database, GitHub).
//
// Each keyword is searched once "cold" and then --repeat more times. The backend reports
// which layer answered and its own processing time in the Server-Timing header; this
// script also measures the full round trip as seen by a client.
//
// Usage:
//   node scripts/benchmark-search.mjs [--url http://localhost:8080] [--repeat 20]
//                                     [--keywords react,vue,...] [--json results.json]
//
// To also measure the database layer, run it twice with a backend restart in between:
// the restart empties the in-memory cache, but Postgres keeps the rows.
// Needs Node 18+ (built-in fetch). No dependencies.

import { writeFileSync } from "node:fs";
import { performance } from "node:perf_hooks";

const DEFAULT_KEYWORDS = [
    "react", "spring boot", "machine learning", "rust web framework", "kubernetes operator",
    "graphql", "redis client", "pdf parser", "static site generator", "chess engine",
];

function parseArgs(argv) {
    const args = { url: "http://localhost:8080", repeat: 20, keywords: DEFAULT_KEYWORDS, json: null };
    for (let i = 0; i < argv.length; i++) {
        const [flag, value] = [argv[i], argv[i + 1]];
        if (flag === "--url") { args.url = value.replace(/\/$/, ""); i++; }
        else if (flag === "--repeat") { args.repeat = Number.parseInt(value, 10); i++; }
        else if (flag === "--keywords") { args.keywords = value.split(",").map((k) => k.trim()).filter(Boolean); i++; }
        else if (flag === "--json") { args.json = value; i++; }
        else if (flag === "--help" || flag === "-h") {
            console.log("node scripts/benchmark-search.mjs [--url URL] [--repeat N] [--keywords a,b,c] [--json FILE]");
            process.exit(0);
        } else {
            console.error(`Unknown argument: ${flag}`);
            process.exit(2);
        }
    }
    if (!Number.isInteger(args.repeat) || args.repeat < 0) {
        console.error("--repeat must be a non-negative integer");
        process.exit(2);
    }
    return args;
}

export function parseServerTiming(header) {
    const match = /desc="?([\w-]+)"?;dur=([\d.]+)/.exec(header ?? "");
    return match ? { source: match[1], serverMs: Number(match[2]) } : null;
}

export function percentile(values, p) {
    if (values.length === 0) return NaN;
    const sorted = [...values].sort((a, b) => a - b);
    const rank = Math.ceil((p / 100) * sorted.length) - 1;
    return sorted[Math.min(sorted.length - 1, Math.max(0, rank))];
}

function fmt(ms) {
    if (Number.isNaN(ms)) return "-";
    return ms < 10 ? ms.toFixed(2) : ms.toFixed(0);
}

async function search(baseUrl, keyword) {
    const url = `${baseUrl}/api/repositories/search?keyword=${encodeURIComponent(keyword)}`;
    const start = performance.now();
    const response = await fetch(url);
    await response.arrayBuffer();
    const clientMs = performance.now() - start;

    if (response.status === 503) {
        const retry = response.headers.get("retry-after");
        throw new Error(`GitHub rate limit reached${retry ? ` (retry in ${retry}s)` : ""}. Set GITHUB_TOKEN on the backend or use fewer keywords.`);
    }
    if (!response.ok) {
        throw new Error(`HTTP ${response.status} for "${keyword}"`);
    }
    const timing = parseServerTiming(response.headers.get("server-timing"));
    if (!timing) {
        throw new Error("Response has no Server-Timing header: is the backend running the version with search metrics?");
    }
    return { keyword, ...timing, clientMs };
}

async function main() {
    const args = parseArgs(process.argv.slice(2));
    console.log(`Benchmarking ${args.url} with ${args.keywords.length} keywords x ${args.repeat + 1} requests\n`);

    const samples = [];
    for (const keyword of args.keywords) {
        for (let i = 0; i <= args.repeat; i++) {
            try {
                samples.push(await search(args.url, keyword));
            } catch (error) {
                console.error(`Stopped: ${error.message}`);
                if (samples.length === 0) process.exit(1);
                break;
            }
        }
        const first = samples.filter((s) => s.keyword === keyword)[0];
        if (first) console.log(`  ${keyword.padEnd(24)} first answer from ${first.source} in ${fmt(first.serverMs)} ms`);
    }

    const sources = ["cache", "database", "github"];
    const rows = sources
        .map((source) => {
            const group = samples.filter((s) => s.source === source);
            const server = group.map((s) => s.serverMs);
            const client = group.map((s) => s.clientMs);
            return {
                source,
                requests: group.length,
                serverP50: percentile(server, 50),
                serverP95: percentile(server, 95),
                clientP50: percentile(client, 50),
                clientP95: percentile(client, 95),
            };
        })
        .filter((row) => row.requests > 0);

    console.log("\nLatency in ms (server = backend processing from Server-Timing, client = full round trip)\n");
    console.log("source     requests   server p50   server p95   client p50   client p95");
    for (const r of rows) {
        console.log(
            `${r.source.padEnd(10)} ${String(r.requests).padStart(8)} ${fmt(r.serverP50).padStart(12)} ${fmt(r.serverP95).padStart(12)} ${fmt(r.clientP50).padStart(12)} ${fmt(r.clientP95).padStart(12)}`,
        );
    }

    const bySource = Object.fromEntries(rows.map((r) => [r.source, r]));
    const cache = bySource.cache;
    if (cache) {
        const hitRate = (cache.requests / samples.length) * 100;
        console.log(`\nCache hit rate: ${hitRate.toFixed(1)}% (${cache.requests}/${samples.length})`);
        for (const slow of ["database", "github"]) {
            const other = bySource[slow];
            if (other && cache.serverP50 > 0) {
                console.log(
                    `Cache vs ${slow}: server p50 ${fmt(cache.serverP50)} ms vs ${fmt(other.serverP50)} ms ` +
                    `(${Math.round(other.serverP50 / cache.serverP50)}x faster), ` +
                    `client p50 ${fmt(cache.clientP50)} ms vs ${fmt(other.clientP50)} ms`,
                );
            }
        }
    }

    if (args.json) {
        writeFileSync(args.json, JSON.stringify({ url: args.url, date: new Date().toISOString(), rows, samples }, null, 2));
        console.log(`\nRaw results written to ${args.json}`);
    }
}

if (import.meta.url === `file://${process.argv[1]}` || process.argv[1]?.endsWith("benchmark-search.mjs")) {
    main();
}
