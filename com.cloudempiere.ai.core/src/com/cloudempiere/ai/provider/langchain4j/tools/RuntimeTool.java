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

import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.service.tool.ToolExecutor;

/**
 * A tool built at run time rather than declared with {@code @Tool}: a specification, the executor that runs it and
 * its hints (AI ADR-064 decision 1, CLD-3167). Platform commands become tools this way: their names and schemas are
 * known only when the command bundles run.
 *
 * @param specification the name, description and parameter schema the model and MCP clients see
 * @param executor      runs a call; it gets the caller's state from the provider, never from the thread
 * @param hints         the same hints {@link ToolHints} gives an {@code @Tool} method
 */
public record RuntimeTool(ToolSpecification specification, ToolExecutor executor, Hints hints) {

    public RuntimeTool {
        if (specification == null || executor == null)
            throw new IllegalArgumentException("A runtime tool needs a specification and an executor");
        if (hints == null)
            hints = Hints.WRITE;
    }

    /** The name the model calls. */
    public String name() {
        return specification.name();
    }

    /**
     * MCP tool hints, as {@link ToolHints} declares them for an {@code @Tool} method.
     *
     * @param readOnly    the tool changes nothing
     * @param destructive a write may delete or overwrite (only meaningful when not read-only)
     * @param idempotent  repeating a write with the same arguments changes nothing more
     * @param openWorld   the tool reaches outside the ERP
     */
    public record Hints(boolean readOnly, boolean destructive, boolean idempotent, boolean openWorld) {

        /** Reads only the ERP. */
        public static final Hints READ_ONLY = new Hints(true, false, false, false);

        /** MCP's defaults: may write, may destroy. */
        public static final Hints WRITE = new Hints(false, true, false, false);

        /** The hints of an {@code @Tool} method's annotation. */
        public static Hints of(ToolHints annotation) {
            return new Hints(annotation.readOnly(), annotation.destructive(), annotation.idempotent(),
                    annotation.openWorld());
        }
    }
}
