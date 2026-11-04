package com.cloudempiere.ai.provider.langchain4j.tools;

import java.util.ArrayList;
import java.util.List;

import org.compiere.util.CLogger;

/**
 * Files produced by tools during the current call, kept per thread (CLD-2549).
 *
 * <p>Collection is opt-in. The caller of a tool (the MCP protocol handler) calls {@link #begin} before the call,
 * on the thread that runs the tool, and {@link #drain} after it, also when the call fails. A tool calls
 * {@link #add} on the thread that runs it; files are collected only between {@code begin()} and {@code drain()}
 * on that thread, and dropped otherwise. The list is removed from the thread when drained, so pooled threads do
 * not keep files between requests.
 */
public final class ToolResultFiles {

    private static final CLogger log = CLogger.getCLogger(ToolResultFiles.class);

    private static final ThreadLocal<List<ToolFile>> FILES = new ThreadLocal<>();

    private ToolResultFiles() {
    }

    /** Opens an empty list for this thread; a list still open from earlier is discarded. */
    public static void begin() {
        FILES.set(new ArrayList<>());
    }

    /**
     * Called by a tool during its call, on the thread that runs the tool. Without an open list
     * ({@link #begin}) the file is dropped.
     */
    public static void add(ToolFile file) {
        if (file == null) {
            return;
        }
        List<ToolFile> files = FILES.get();
        if (files == null) {
            log.fine("Tool file " + file.name() + " dropped: no caller collects files on this thread");
            return;
        }
        files.add(file);
    }

    /** Returns this thread's files and closes the list. */
    public static List<ToolFile> drain() {
        List<ToolFile> files = FILES.get();
        FILES.remove();
        return files != null ? new ArrayList<>(files) : new ArrayList<>();
    }

    /** Closes this thread's list without returning the files. */
    public static void clear() {
        FILES.remove();
    }
}
