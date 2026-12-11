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

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Hints for a {@code @Tool} method, sent to MCP clients as tool annotations in {@code tools/list}.
 * The hints are advice for the client, not enforcement.
 *
 * <p>A tool method <b>without</b> this annotation is advertised with no annotations at all, so MCP's own
 * defaults apply: the client assumes it may write and may destroy data. Mark every tool that only reads with
 * {@code @ToolHints(readOnly = true)} (or just {@code @ToolHints}).
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ToolHints {

    /** The tool does not change data. */
    boolean readOnly() default true;

    /** The tool may delete or overwrite data. Meaningful only when {@code readOnly = false}. */
    boolean destructive() default true;

    /**
     * Calling the tool again with the same arguments has no further effect. Meaningful only when
     * {@code readOnly = false}.
     */
    boolean idempotent() default false;

    /** The tool reaches systems outside iDempiere (web, mail, other services). */
    boolean openWorld() default false;
}
