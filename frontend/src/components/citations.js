// Splits an answer like "Use acme/x [1][2]." into text and citation parts, so each [n]
// can be rendered as a link to source n. Numbers with no matching source stay as text.
export function splitCitations(answer, sources) {
    const byNumber = new Map(sources.map((source) => [source.number, source]));
    const parts = [];
    let last = 0;
    for (const match of answer.matchAll(/\[(\d{1,2})]/g)) {
        const source = byNumber.get(Number(match[1]));
        if (!source) continue;
        if (match.index > last) parts.push({ text: answer.slice(last, match.index) });
        parts.push({ source });
        last = match.index + match[0].length;
    }
    if (last < answer.length) parts.push({ text: answer.slice(last) });
    return parts;
}

// Cited sources first, each group in source order.
export function orderSources(sources) {
    return [...sources].sort((a, b) => Number(b.cited) - Number(a.cited) || a.number - b.number);
}
