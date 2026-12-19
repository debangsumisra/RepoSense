// Run with: npm test (Node's built-in test runner, no dependencies).
import { test } from "node:test";
import assert from "node:assert/strict";
import { orderSources, splitCitations } from "./citations.js";

const SOURCES = [
    { number: 1, repository: "acme/a", url: "https://github.com/acme/a", cited: false },
    { number: 2, repository: "acme/b", url: "https://github.com/acme/b", cited: true },
];

test("turns [n] into source links and keeps the text around them", () => {
    const parts = splitCitations("Use acme/b [2], or acme/a [1][2].", SOURCES);

    assert.deepEqual(parts.map((p) => p.text ?? `#${p.source.number}`),
        ["Use acme/b ", "#2", ", or acme/a ", "#1", "#2", "."]);
});

test("leaves numbers that are not sources as plain text", () => {
    const parts = splitCitations("See [7] and [x].", SOURCES);

    assert.deepEqual(parts, [{ text: "See [7] and [x]." }]);
});

test("handles answers that start or end with a citation, and empty answers", () => {
    assert.deepEqual(splitCitations("[1] first", SOURCES).map((p) => p.text ?? p.source.number), [1, " first"]);
    assert.deepEqual(splitCitations("last [2]", SOURCES).map((p) => p.text ?? p.source.number), ["last ", 2]);
    assert.deepEqual(splitCitations("", SOURCES), []);
});

test("does not treat the answer as HTML", () => {
    const parts = splitCitations("<img src=x onerror=alert(1)> [1]", SOURCES);

    assert.equal(parts[0].text, "<img src=x onerror=alert(1)> ");  // rendered by React as text
});

test("orders cited sources first, then by number, without mutating the input", () => {
    const input = [...SOURCES, { number: 3, repository: "acme/c", cited: true }];

    assert.deepEqual(orderSources(input).map((s) => s.number), [2, 3, 1]);
    assert.deepEqual(input.map((s) => s.number), [1, 2, 3]);
});
