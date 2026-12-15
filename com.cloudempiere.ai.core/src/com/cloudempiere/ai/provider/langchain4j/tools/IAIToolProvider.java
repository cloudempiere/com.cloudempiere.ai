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

import java.util.List;
import java.util.Properties;

/**
 * Service provider interface for domain bundles that contribute LangChain4j {@code @Tool} objects, or tools built
 * at run time ({@link RuntimeTool}), to the AI chat and the MCP endpoint. Register an implementation as an OSGi
 * service; the AI core collects them with {@link AIToolProviders#collect(Properties)} and
 * {@link AIToolProviders#collectRuntime(Properties, RuntimeToolContext)}.
 *
 * <p><b>Thread safety:</b> an implementation is a shared singleton (one OSGi service) and is called concurrently by
 * many chat and MCP requests. Keep no per-request state in its fields; put the caller's state (ctx, role) in the
 * tool objects that {@link #createTools(Properties)} creates for each call.
 */
public interface IAIToolProvider {

    /** Stable name; also the sort key. */
    String getName();

    /** False hides all this provider's tools for this caller (feature switch, role, missing dependency). */
    boolean isAvailable(Properties ctx);

    /** {@code @Tool} objects bound to ctx. Return only the objects this caller may use. Never null. */
    List<Object> createTools(Properties ctx);

    /**
     * Tools built at run time, bound to ctx (AI ADR-064 decision 1): for tools whose names and schemas are not known
     * when the bundle is compiled, such as platform commands. The same rule as {@link #createTools(Properties)}:
     * return only the tools this caller may use. Never null.
     *
     * @param ctx  the caller's context; bind the tools to it, never to the thread's
     * @param call the channel and the AI provider the tools are built for
     */
    default List<RuntimeTool> createRuntimeTools(Properties ctx, RuntimeToolContext call) {
        return List.of();
    }
}
