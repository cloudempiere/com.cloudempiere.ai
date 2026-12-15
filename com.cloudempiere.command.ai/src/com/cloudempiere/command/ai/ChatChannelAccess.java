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
package com.cloudempiere.command.ai;

import org.osgi.service.component.annotations.Component;

import com.cloudempiere.command.CommandContext;
import com.cloudempiere.command.IChannelAccess;

/** The {@code chat} rule: AI access. A person's Apply from the chat passes it; the AI's never reaches it. */
@Component(service = IChannelAccess.class, immediate = true)
public class ChatChannelAccess extends AIChannelAccess {

    @Override
    public String channel() {
        return CommandContext.CHANNEL_CHAT;
    }
}
