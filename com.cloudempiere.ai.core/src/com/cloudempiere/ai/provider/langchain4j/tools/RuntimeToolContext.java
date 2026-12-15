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
 * What a provider needs, besides the caller's context, to build runtime tools: the channel that will call them and
 * the AI provider in use, whose user acts for the caller (AI ADR-007). The chat and the MCP endpoint fill it in.
 *
 * @param channel    {@link #CHAT} or {@link #MCP}
 * @param providerId AIG_Provider_ID of the provider in use
 * @param aiUserId   AD_User_ID of that provider's AI user; 0 when it has none
 */
public record RuntimeToolContext(String channel, int providerId, int aiUserId) {

    /** The AI chat, including its streaming and execute paths. */
    public static final String CHAT = "chat";

    /** The MCP endpoint, for external agents. */
    public static final String MCP = "mcp";
}
