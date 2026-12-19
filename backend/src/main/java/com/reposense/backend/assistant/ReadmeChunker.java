package com.reposense.backend.assistant;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Splits a README into chunks small enough to embed and to quote in a prompt.
 * Chunks follow the markdown structure: a chunk never spans two sections, and each one
 * starts with the repository name and its section heading, so a chunk still says what it
 * is about once it is retrieved on its own.
 */
public final class ReadmeChunker {

    private static final Pattern HTML_COMMENT = Pattern.compile("(?s)<!--.*?-->");
    private static final Pattern HTML_TAG = Pattern.compile("<[^>]+>");
    // Images and badges carry no meaning for search: ![alt](url) and [![badge](img)](link).
    private static final Pattern LINKED_IMAGE = Pattern.compile("\\[!\\[[^]]*]\\([^)]*\\)]\\([^)]*\\)");
    private static final Pattern IMAGE = Pattern.compile("!\\[[^]]*]\\([^)]*\\)");
    private static final Pattern HEADING = Pattern.compile("^#{1,6}\\s+(.*?)\\s*#*\\s*$");
    private static final Pattern BLANK_LINES = Pattern.compile("\\n{3,}");

    private final int maxChars;
    private final int maxChunks;

    public ReadmeChunker(int maxChars, int maxChunks) {
        if (maxChars < 200) {
            throw new IllegalArgumentException("maxChars must be at least 200");
        }
        this.maxChars = maxChars;
        this.maxChunks = maxChunks;
    }

    public List<String> chunk(String repository, String readme) {
        if (readme == null || readme.isBlank()) {
            return List.of();
        }
        String cleaned = clean(readme);

        List<String> chunks = new ArrayList<>();
        String heading = "";
        StringBuilder section = new StringBuilder();
        boolean inCodeBlock = false;

        for (String line : cleaned.split("\n", -1)) {
            if (line.strip().startsWith("```")) {
                inCodeBlock = !inCodeBlock;
            }
            var match = inCodeBlock ? null : HEADING.matcher(line);
            if (match != null && match.matches()) {
                addSection(chunks, repository, heading, section.toString());
                heading = match.group(1);
                section.setLength(0);
            } else {
                section.append(line).append('\n');
            }
            if (chunks.size() >= maxChunks) {
                return chunks.subList(0, maxChunks);
            }
        }
        addSection(chunks, repository, heading, section.toString());
        return chunks.size() > maxChunks ? chunks.subList(0, maxChunks) : chunks;
    }

    private void addSection(List<String> chunks, String repository, String heading, String body) {
        String text = body.strip();
        if (text.isEmpty()) {
            return;
        }
        String header = "Repository: " + repository + (heading.isEmpty() ? "" : "\nSection: " + heading) + "\n\n";
        int room = maxChars - header.length();

        // Pack paragraphs up to the size limit; split a paragraph that is too long by itself.
        StringBuilder current = new StringBuilder();
        for (String paragraph : text.split("\\n\\s*\\n")) {
            String para = paragraph.strip();
            while (para.length() > room) {
                flush(chunks, header, current);
                int cut = lastBreak(para, room);
                chunks.add(header + para.substring(0, cut).strip());
                para = para.substring(cut).strip();
            }
            if (current.length() + para.length() + 2 > room) {
                flush(chunks, header, current);
            }
            if (!para.isEmpty()) {
                if (!current.isEmpty()) {
                    current.append("\n\n");
                }
                current.append(para);
            }
        }
        flush(chunks, header, current);
    }

    private static void flush(List<String> chunks, String header, StringBuilder current) {
        if (!current.isEmpty()) {
            chunks.add(header + current);
            current.setLength(0);
        }
    }

    /** Last newline or space before {@code limit}, so words are not cut in half. */
    private static int lastBreak(String text, int limit) {
        int newline = text.lastIndexOf('\n', limit);
        if (newline > limit / 2) {
            return newline;
        }
        int space = text.lastIndexOf(' ', limit);
        return space > limit / 2 ? space : limit;
    }

    static String clean(String readme) {
        String text = readme.replace("\r\n", "\n");
        text = HTML_COMMENT.matcher(text).replaceAll("");
        text = LINKED_IMAGE.matcher(text).replaceAll("");
        text = IMAGE.matcher(text).replaceAll("");
        text = HTML_TAG.matcher(text).replaceAll("");
        return BLANK_LINES.matcher(text).replaceAll("\n\n").strip();
    }
}
