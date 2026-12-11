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

/**
 * A file a tool produced during its call (for example a PDF). Added with {@link ToolResultFiles#add}; MCP embeds
 * it as a resource in the tools/call result (CLD-2549).
 *
 * @param name     file name, shown to the client
 * @param mimeType MIME type, for example {@code application/pdf}
 * @param content  the bytes
 */
public record ToolFile(String name, String mimeType, byte[] content) {
}
