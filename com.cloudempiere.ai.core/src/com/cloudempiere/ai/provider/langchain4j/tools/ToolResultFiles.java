/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 2026 Cloudempiere                                            *
 * This program is free software; you can redistribute it and/or modify it    *
 * under the terms version 2 of the GNU General Public License as published   *
 * by the Free Software Foundation. This program is distributed in the hope   *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied *
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.           *
 * See the GNU General Public License for more details.                       *
 * You should have received a copy of the GNU General Public License along    *
 * with this program; if not, write to the Free Software Foundation, Inc.,    *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                     *
 *****************************************************************************/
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
