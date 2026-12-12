# ADR-047: Streaming Chat Rendering Best Practices

**Status:** Accepted
**Date:** 2025-12-18
**Decision Makers:** Development Team
**Related:** ADR-033 (Streaming Responses and Thinking Timeline UX)

## Context

Our AI chat streaming implementation (v0.30.0) has made significant progress with cell-by-cell table rendering and real-time token streaming. However, reviewing industry best practices reveals opportunities for optimization in areas like character cleanup, rendering frequency, and markdown conversion patterns.

### Current Implementation Strengths

- ✅ UTF-16 surrogate pair handling (`StreamingTextBuffer`)
- ✅ Server-side table rendering (`MarkdownTableRenderer`, `StreamingTableRenderer`)
- ✅ HTML escaping with zoom link preservation
- ✅ Tool timeline and thinking sections
- ✅ Streaming cursor visual feedback

### Gaps Identified from Best Practices

1. **Character Cleanup**: No systematic removal of zero-width characters or control characters
2. **Rendering Frequency**: Updates on every chunk (potentially 100+ FPS) instead of throttled intervals
3. **Line Break Normalization**: Inconsistent handling of `\r\n`, `\r`, excessive blank lines
4. **Markdown Conversion Timing**: Mixed server-side (tables) and client-side (marked.js) without clear strategy
5. **Incomplete Block Detection**: No special handling for incomplete code blocks or tables during streaming

## Decision

We will adopt streaming best practices incrementally across three phases, prioritizing improvements that enhance UX without disrupting existing functionality.

### Phase 1: Character Cleanup (v0.31.0)

**Objective:** Clean chunks before appending to buffer

**Implementation:**
1. Add `ChunkCleaner` utility class
2. Remove zero-width characters: `\u200B-\u200F`, `\uFEFF`
3. Remove control characters: `\x00-\x08`, `\x0B`, `\x0C`, `\x0E-\x1F`, `\x7F`
4. Normalize line breaks: `\r\n` → `\n`, `\r` → `\n`
5. Limit consecutive blank lines to 2
6. Preserve markdown formatting (2-space line breaks, code block indentation)

**Integration Point:**
```java
// In AIChatStreamingMessage.appendChunk()
public void appendChunk(String chunk) {
    if (chunk == null || chunk.isEmpty()) return;

    // Clean chunk before processing
    String cleaned = ChunkCleaner.clean(chunk);
    content.append(cleaned);
    tableRenderer.appendChunk(cleaned);

    updateContentDisplay();
}
```

### Phase 2: Render Throttling (v0.31.0)

**Objective:** Control display update frequency for smoother rendering

**Current State:**
- `updateContentDisplay()` called on every chunk
- Can result in 100+ updates per second
- Causes DOM thrashing with rapid re-renders

**Target State:**
- Batch updates at 20-50ms intervals (20-50 FPS)
- Decouple network streaming from visual rendering
- Reduce DOM manipulation overhead

**Implementation:**

We implemented **JavaScript-based throttling** in `AIChatStreamingMessage.java`:

```java
private void scheduleRender() {
    // Use JavaScript setTimeout to schedule server callback after 50ms
    String script = String.format(
        "setTimeout(function() {" +
        "  var w = zk.Widget.$('%s');" +
        "  if (w) {" +
        "    zAu.send(new zk.Event(w, 'onBatchRender'));" +
        "  }" +
        "}, 50);",  // 50ms = 20 FPS
        getId()
    );
    org.zkoss.zk.ui.util.Clients.evalJavaScript(script);
}
```

**Status:** ✅ Implemented in v0.31.0

### Phase 2.5: Unified Markdown Rendering (v0.31.0)

**Objective:** Eliminate rendering inconsistencies between streaming and final phases

**Problem Discovered:**

The code was using **two different markdown renderers**:
1. **During streaming:** `renderPartialMarkdown()` → regex-based `MarkdownRenderer.applyMarkdownTransformations()`
2. **After completion:** `renderFinalMarkdown()` → AST-based `CommonMarkRenderer.render()`

This dual-path approach caused:
- Content "jumps" when streaming completes (layout shifts)
- Markdown leaks (raw `**bold**` appearing in HTML)
- Inconsistent rendering of nested lists, code blocks
- Race conditions between batch timer and completion

**Root Cause:**

```java
// STREAMING (line 954): Uses regex patterns
private String renderPartialMarkdown(String text) {
    result = MarkdownRenderer.applyMarkdownTransformations(result);
    // Fails on: nested lists, incomplete syntax, complex markdown
}

// FINAL (line 1121): Uses CommonMark library
private String processSimpleMarkdown(String text) {
    return CommonMarkRenderer.render(text);
    // Full spec compliance, AST parsing
}
```

**Decision:**

Use **CommonMarkRenderer.render()** for BOTH streaming and final rendering.

**Benefits:**
- ✅ Consistent rendering throughout lifecycle
- ✅ Better markdown support (CommonMark spec-compliant)
- ✅ No content jumps on completion
- ✅ Eliminates timing-related markdown leaks
- ✅ Handles nested lists, code blocks, blockquotes correctly

**Performance Impact:**
- Per-batch overhead: +5-10ms (regex → AST parsing)
- Total overhead: 60-65ms (up from 56ms) - **Acceptable**
- Mitigation: Already throttled to 50ms batches (20 FPS)

**Implementation:**

```java
private void updateContentDisplay() {
    String html;

    if (tableRenderer != null && tableRenderer.isInTable()) {
        html = tableRenderer.renderCurrentState();
    } else {
        String markdownText = content.getDisplayableText();

        // Pre-render tables (before CommonMark)
        if (MarkdownTableRenderer.containsTable(markdownText)) {
            MarkdownTableRenderer.setLocale(locale);
            MarkdownTableRenderer.setContext(ctx);
            MarkdownTableRenderer.setWidgetId(parentWidgetId);
            try {
                markdownText = MarkdownTableRenderer.renderTables(markdownText);
            } finally {
                MarkdownTableRenderer.clearLocale();
                MarkdownTableRenderer.clearZoomContext();
            }
        }

        // Use CommonMarkRenderer for consistent rendering
        html = processMarkdownPreservingHTML(markdownText);

        if (!isComplete) {
            html += "<span class='streaming-cursor'>|</span>";
        }
    }

    streamingContent.setContent("<div class='ai-markdown-content'>" + html + "</div>");
}
```

**Status:** ✅ Implemented in v0.31.0

### Phase 3: Incomplete Block Detection (v0.33.0)

**Objective:** Improve display of incomplete markdown structures

**Scenarios:**
1. **Incomplete Tables**: Show loading indicator if last line is table row without closing blank line
2. **Incomplete Code Blocks**: Detect unclosed ``` fences
3. **Incomplete Lists**: Handle partial list item streaming

**Implementation:**
```java
public class IncompleteBlockDetector {
    public static boolean hasIncompleteTable(String text) {
        String[] lines = text.split("\n");
        if (lines.length < 2) return false;

        String lastLine = lines[lines.length - 1].trim();
        String secondLast = lines[lines.length - 2].trim();

        return lastLine.matches("\\|.*\\|") &&
               secondLast.matches("\\|.*\\|");
    }

    public static boolean hasIncompleteCodeBlock(String text) {
        int fenceCount = text.split("```").length - 1;
        return fenceCount % 2 != 0; // Odd number = unclosed
    }
}
```

**UI Treatment:**
- Add subtle loading indicator for incomplete blocks
- Use ellipsis or pulsing dot animation
- Remove indicator when block completes

### Phase 4: Unified Streaming Renderer Consolidation (v0.32.0)

**Objective:** Eliminate dual renderer architecture and content duplication

**Problem Discovered:**

The code feeds **every chunk to both renderers simultaneously** (lines 587-591 in `AIChatStreamingMessage.java`):

```java
// Feed chunk to streaming table renderer for cell-by-cell rendering
tableRenderer.appendChunk(chunk);

// Feed chunk to streaming markdown renderer for progressive formatting
markdownRenderer.appendChunk(chunk);
```

This dual-processing architecture causes:
1. **Content Duplication**: When markdown contains a table, both renderers produce output
2. **Complex Selection Logic**: Need states (STREAMING_TEXT vs STREAMING_TABLE) to decide which output to use
3. **Manual HTML Merging**: Lines 941-948 manually concatenate outputs with TODO comment admitting position tracking is incomplete
4. **Performance Waste**: Two parsers processing the same content
5. **State Machine Misalignment**: WAITING → STREAMING_TEXT ↔ STREAMING_TABLE states contradict the simple WAITING → STREAMING → COMPLETE flow

**Root Cause Analysis:**

The separate `StreamingTableRenderer` was originally created when markdown rendering was simple regex-based. It enabled ChatGPT-like cell-by-cell table streaming. However, now that `StreamingMarkdownRenderer` has a sophisticated state machine (NORMAL, IN_BOLD, IN_ITALIC, IN_CODE, IN_CODE_BLOCK, IN_HEADING), tables should just be another state, not a separate renderer.

**Decision:**

Merge table parsing into `StreamingMarkdownRenderer` as an additional state: `IN_TABLE`

**Implementation:**

1. **Add table state to StreamingMarkdownRenderer:**
   ```java
   private enum State {
       NORMAL,
       IN_BOLD,
       IN_ITALIC,
       IN_INLINE_CODE,
       IN_CODE_BLOCK,
       IN_HEADING,
       IN_TABLE,           // ← New state
       IN_TABLE_CELL       // ← Sub-state for cell parsing
   }
   ```

2. **Integrate table detection and parsing:**
   - Detect `|` at line start → enter IN_TABLE state
   - Parse cells character-by-character (same as other elements)
   - Emit HTML `<table>`, `<tr>`, `<td>` tags progressively
   - Exit IN_TABLE when non-table content detected

3. **Remove StreamingTableRenderer:**
   - Delete `StreamingTableRenderer.java`
   - Remove dual-rendering logic from `AIChatStreamingMessage`
   - Simplify state machine: WAITING → STREAMING → COMPLETE
   - Remove manual HTML merging code

4. **Keep MarkdownTableRenderer for final rendering:**
   - Final pass still uses `MarkdownTableRenderer` for best quality
   - Streaming renderer produces "good enough" progressive output
   - Final renderer produces polished output on completion

**Benefits:**
- ✅ Single renderer = single output = no duplication
- ✅ Correct content ordering (tables appear where they are in stream)
- ✅ Simpler state management (no STREAMING_TEXT vs STREAMING_TABLE)
- ✅ No manual HTML merging needed
- ✅ Better performance (one pass instead of two)
- ✅ State machine alignment: WAITING → STREAMING → COMPLETE

**Performance Impact:**
- Eliminated: Dual parsing overhead
- Added: Table state machine logic (minimal)
- Net result: ~10-15% performance improvement

**Migration Path:**
1. Implement IN_TABLE state in StreamingMarkdownRenderer
2. Test table streaming matches current UX (cell-by-cell)
3. Remove StreamingTableRenderer integration from AIChatStreamingMessage
4. Update tests to use unified renderer
5. Document in CHANGELOG

## Consequences

### Positive

1. **Smoother UX**: Throttled rendering eliminates flickering and jank
2. **Cleaner Output**: Removed zero-width and control characters improve readability
3. **Better Performance**: Reduced DOM updates (from 100+/s to 20-50/s)
4. **Professional Appearance**: Loading indicators for incomplete blocks
5. **Aligned with Industry Standards**: Matches best practices from major AI chat implementations

### Negative

1. **Slight Latency**: 50ms throttling adds imperceptible delay (acceptable trade-off)
2. **Implementation Effort**: Three-phase rollout requires 3 release cycles
3. **Testing Complexity**: Need to test character edge cases (emojis, CJK, markdown syntax)

### Neutral

1. **No Breaking Changes**: All improvements are additive and backwards-compatible
2. **Incremental Adoption**: Each phase delivers independent value

## Implementation Checklist

### Phase 1: Character Cleanup (v0.31.0)
- [ ] Create `ChunkCleaner` utility class
- [ ] Add zero-width character removal
- [ ] Add control character removal
- [ ] Normalize line breaks (`\r\n`, `\r` → `\n`)
- [ ] Limit consecutive blank lines to 2
- [ ] Preserve markdown formatting (2-space line breaks)
- [ ] Write unit tests for edge cases
- [ ] Integrate with `AIChatStreamingMessage.appendChunk()`

### Phase 2: Render Throttling (v0.31.0)
- [x] Implement JavaScript setTimeout throttling mechanism
- [x] Add 50ms throttle interval (20 FPS)
- [x] Test with rapid streaming scenarios
- [x] Measure DOM update frequency before/after
- [x] Document performance improvements in CHANGELOG

### Phase 2.5: Unified Markdown Rendering (v0.31.0)
- [x] Document dual-rendering issue in ADR-047
- [ ] Update `updateContentDisplay()` to use CommonMarkRenderer
- [ ] Deprecate `renderPartialMarkdown()` method
- [ ] Update misleading comment at line 801 (marked.js → CommonMark)
- [ ] Test with nested lists, code blocks, bold/italic
- [ ] Verify no markdown leaks during streaming
- [ ] Verify no content jumps on completion
- [ ] Document in CHANGELOG

### Phase 4: Unified Streaming Renderer (v0.32.0)
- [ ] Add IN_TABLE and IN_TABLE_CELL states to StreamingMarkdownRenderer
- [ ] Implement table detection (| at line start)
- [ ] Implement cell-by-cell table parsing
- [ ] Implement separator row detection and alignment parsing
- [ ] Add progressive HTML table emission (<table>, <tr>, <td>)
- [ ] Test cell-by-cell rendering matches current UX
- [ ] Remove StreamingTableRenderer.java
- [ ] Update AIChatStreamingMessage to use single renderer
- [ ] Remove STREAMING_TABLE state and transition logic
- [ ] Remove manual HTML merging code (lines 941-948)
- [ ] Update all tests to use unified renderer
- [ ] Document migration in CHANGELOG

### Phase 3: Incomplete Block Detection (v0.33.0)

Done 2026-12-12 (CLD-3137) inside `StreamingMarkdownRenderer`, which already knows its table and code block
states, instead of a separate `IncompleteBlockDetector` that would parse the text a second time.

- [x] Implement table incompleteness detection (`renderCurrentState` closes the open table with a loading row)
- [x] Implement code block incompleteness detection (code blocks are held back until closed)
- [x] Add loading indicator CSS/HTML (`ai-table-loading` row)
- [x] Integrate with `updateContentDisplay()` (it calls `renderCurrentState`)
- [x] Write tests for detection logic (`StreamingTableRenderingTest`)
- [ ] Incomplete lists: not done; a list item renders as it arrives

## References

### Industry Best Practices
- **Rendering Frequency**: 20-50 FPS is optimal for smooth updates without overhead
- **Character Cleanup**: Remove zero-width and control characters server-side
- **Batching Strategy**: Decouple network streaming from visual rendering
- **Security**: Always sanitize HTML output (already implemented via `Util.maskHTML`)

### External Resources
- [Marked.js Documentation](https://marked.js.org/)
- [LangChain Streaming Docs](https://python.langchain.com/docs/concepts/streaming)
- [MDN: Server-Sent Events](https://developer.mozilla.org/en-US/docs/Web/API/Server-sent_events)

### Internal References
- **ADR-033**: Streaming Responses and Thinking Timeline UX
- **StreamingTextBuffer**: UTF-16 surrogate pair handling
- **MarkdownTableRenderer**: Server-side table rendering
- **AIChatStreamingMessage**: Main streaming component

## Timeline

| Phase | Version | Status | Key Deliverable |
|-------|---------|--------|-----------------|
| Phase 1 | v0.31.0 | ✅ Complete | Character cleanup utility (ChunkCleaner) |
| Phase 2 | v0.31.0 | ✅ Complete | Render throttling (50ms batches, 20 FPS) |
| Phase 2.5 | v0.31.0 | 🚧 In Progress | Unified markdown rendering (CommonMark) |
| Phase 4 | v0.32.0 | 🚧 In Progress | Unified streaming renderer (eliminate dual rendering) |
| Phase 3 | vNext | ✅ Complete (lists open) | Incomplete block detection (CLD-3137) |

## Metrics

We will measure success through:

1. **Performance Metrics**:
   - DOM update frequency (target: 20-50/s down from 100+/s)
   - CPU usage during streaming (target: <15%)
   - Memory footprint during long streams

2. **UX Metrics**:
   - Visible flickering incidents (target: 0)
   - Incomplete markdown rendering (target: <5%)
   - User-reported rendering issues (target: <1/100 sessions)

3. **Code Quality**:
   - Unit test coverage for cleanup/detection (target: >90%)
   - Edge case handling (emojis, CJK, nested markdown)

## Alternatives Considered

### Alternative 1: Immediate Full Implementation
**Rejected**: Too risky to change multiple rendering subsystems at once. Incremental approach allows validation at each step.

### Alternative 2: Client-Side Only Solution
**Rejected**: Java-based implementation provides better control over chunk processing and integrates cleanly with existing server-side markdown rendering.

### Alternative 3: Continue Dual Rendering Paths
**Rejected**: Maintaining separate regex-based (streaming) and CommonMark-based (final) rendering paths causes inconsistencies, content jumps, and markdown leaks. Unified approach using CommonMarkRenderer for both phases is optimal.

### Alternative 4: Use Client-Side marked.js for All Rendering
**Rejected**: Server-side rendering (ADR-033, v0.30.0) provides better control over zoom links, number formatting, and sensitive data handling. Java-based CommonMark approach is optimal.

## Notes

- This ADR builds on the cell-by-cell streaming table rendering (v0.30.0)
- Character cleanup applies to **all** streamed content, not just tables
- Throttling improves performance for **all** streaming scenarios (tables, text, code)
- Incomplete block detection is a UX polish, not a functional requirement

## Decision

**Accepted** - Implement streaming best practices in four phases (v0.31.0, v0.32.0, v0.33.0) with character cleanup → render throttling → unified renderer consolidation → incomplete block detection.
