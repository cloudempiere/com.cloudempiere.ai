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
import com.cloudempiere.command.ICommand;
import com.cloudempiere.command.Mode;
import com.cloudempiere.command.UserError;

/**
 * The {@code mcp} rule: AI access, and no {@link Mode#APPLY} at all: external agents only validate (AI ADR-064 open
 * point 2).
 */
@Component(service = IChannelAccess.class, immediate = true)
public class McpChannelAccess extends AIChannelAccess {

    static final String NO_APPLY = "External agents only validate: a person applies the plan in iDempiere";

    @Override
    public String channel() {
        return CommandContext.CHANNEL_MCP;
    }

    @Override
    public UserError check(CommandContext run, ICommand command) {
        if (run.mode() == Mode.APPLY)
            return UserError.of(UserError.ACCESS_DENIED, NO_APPLY);
        return super.check(run, command);
    }
}
