package com.cloudempiere.ai.provider.langchain4j.tools;

import java.util.ArrayList;
import java.util.List;

/**
 * Files produced by tools during the current call, kept per thread (CLD-2549).
 *
 * <p>A tool calls {@link #add}; the caller of the tool (MCP protocol handler, chat) {@link #clear}s before the
 * call and {@link #drain}s after it. The value is removed from the thread when drained or cleared, so pooled
 * threads do not keep files between requests.
 */
public final class ToolResultFiles {

    private static final ThreadLocal<List<ToolFile>> FILES = new ThreadLocal<>();

    private ToolResultFiles() {
    }

    /** Called by a tool during its call. */
    public static void add(ToolFile file) {
        if (file == null) {
            return;
        }
        List<ToolFile> files = FILES.get();
        if (files == null) {
            files = new ArrayList<>();
            FILES.set(files);
        }
        files.add(file);
    }

    /** Returns this thread's files and clears them. */
    public static List<ToolFile> drain() {
        List<ToolFile> files = FILES.get();
        FILES.remove();
        return files != null ? new ArrayList<>(files) : new ArrayList<>();
    }

    public static void clear() {
        FILES.remove();
    }
}
