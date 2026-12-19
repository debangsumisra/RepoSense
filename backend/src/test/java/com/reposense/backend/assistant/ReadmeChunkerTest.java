package com.reposense.backend.assistant;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReadmeChunkerTest {

    private final ReadmeChunker chunker = new ReadmeChunker(400, 10);

    @Test
    void emptyReadmeHasNoChunks() {
        assertThat(chunker.chunk("a/b", null)).isEmpty();
        assertThat(chunker.chunk("a/b", "   \n ")).isEmpty();
        assertThat(chunker.chunk("a/b", "<!-- only a comment -->\n![logo](logo.png)")).isEmpty();
    }

    @Test
    void splitsBySectionAndLabelsEachChunk() {
        String readme = """
                # fast-parser
                A fast JSON parser.

                ## Install
                npm install fast-parser

                ## Usage
                Call parse().
                """;

        List<String> chunks = chunker.chunk("acme/fast-parser", readme);

        assertThat(chunks).containsExactly(
                "Repository: acme/fast-parser\nSection: fast-parser\n\nA fast JSON parser.",
                "Repository: acme/fast-parser\nSection: Install\n\nnpm install fast-parser",
                "Repository: acme/fast-parser\nSection: Usage\n\nCall parse().");
    }

    @Test
    void textBeforeTheFirstHeadingHasNoSectionLabel() {
        assertThat(chunker.chunk("a/b", "Intro text.\n\n## Next\nMore."))
                .first().isEqualTo("Repository: a/b\n\nIntro text.");
    }

    @Test
    void removesBadgesImagesHtmlAndComments() {
        String readme = """
                [![Build](https://ci/badge.svg)](https://ci) ![logo](logo.png)
                <p align="center"><b>Bold</b> claim</p>
                <!-- hidden
                note -->
                Real text.
                """;

        assertThat(chunker.chunk("a/b", readme)).singleElement().satisfies(chunk -> {
            assertThat(chunk).contains("Bold claim").contains("Real text.");
            assertThat(chunk).doesNotContain("badge.svg", "logo.png", "<p", "hidden");
        });
    }

    @Test
    void headingsInsideCodeBlocksAreNotSections() {
        String readme = """
                ## Config
                ```bash
                # this is a shell comment
                export X=1
                ```
                """;

        assertThat(chunker.chunk("a/b", readme)).singleElement().satisfies(chunk ->
                assertThat(chunk).startsWith("Repository: a/b\nSection: Config\n\n")
                        .contains("# this is a shell comment"));
    }

    @Test
    void longSectionsAreSplitWithinTheLimitWithoutCuttingWords() {
        String paragraph = "word ".repeat(300).strip();  // ~1500 chars, one paragraph

        List<String> chunks = chunker.chunk("a/b", "## Big\n" + paragraph + "\n\nTail paragraph.");

        assertThat(chunks).hasSizeGreaterThan(3).allSatisfy(chunk -> {
            assertThat(chunk.length()).isLessThanOrEqualTo(400);
            assertThat(chunk).startsWith("Repository: a/b\nSection: Big\n\n");
            assertThat(chunk.substring(chunk.indexOf("\n\n") + 2)).matches("(?s)(word ?)+(\\n\\nTail paragraph\\.)?");
        });
        String all = String.join(" ", chunks.stream().map(c -> c.substring(c.indexOf("\n\n") + 2)).toList());
        assertThat(all.split("word", -1)).hasSize(301);  // every word kept exactly once
        assertThat(chunks.getLast()).endsWith("Tail paragraph.");
    }

    @Test
    void smallParagraphsArePackedTogether() {
        String readme = "## S\n" + "One.\n\nTwo.\n\nThree.";

        assertThat(chunker.chunk("a/b", readme)).containsExactly(
                "Repository: a/b\nSection: S\n\nOne.\n\nTwo.\n\nThree.");
    }

    @Test
    void stopsAtTheChunkLimit() {
        StringBuilder readme = new StringBuilder();
        for (int i = 0; i < 50; i++) {
            readme.append("## Section ").append(i).append("\ntext ").append(i).append("\n");
        }

        List<String> chunks = new ReadmeChunker(400, 5).chunk("a/b", readme.toString());

        assertThat(chunks).hasSize(5);
        assertThat(chunks.getLast()).contains("Section 4");
    }

    @Test
    void handlesWindowsLineEndings() {
        assertThat(chunker.chunk("a/b", "# T\r\nLine one\r\n\r\nLine two\r\n"))
                .containsExactly("Repository: a/b\nSection: T\n\nLine one\n\nLine two");
    }

    @Test
    void rejectsTinyLimits() {
        assertThatThrownBy(() -> new ReadmeChunker(50, 5)).isInstanceOf(IllegalArgumentException.class);
    }
}
