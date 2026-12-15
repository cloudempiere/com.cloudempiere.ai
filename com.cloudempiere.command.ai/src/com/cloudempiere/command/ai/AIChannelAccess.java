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

import java.util.Properties;

import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.provider.langchain4j.AIAccessDeniedException;
import com.cloudempiere.command.CommandContext;
import com.cloudempiere.command.IChannelAccess;
import com.cloudempiere.command.ICommand;
import com.cloudempiere.command.UserError;

/**
 * The channel rule of the AI channels (workspace ADR-136 amendment 2026-12-14 point 2, AI ADR-064 section 3): a run
 * on {@code chat} or {@code mcp} needs the caller's AI access (AI ADR-058), on top of the role's access to the
 * command. Neither check replaces the other.
 */
public abstract class AIChannelAccess implements IChannelAccess {

    @Override
    public UserError check(CommandContext run, ICommand command) {
        if (!hasAIAccess(run.ctx()))
            return UserError.of(UserError.ACCESS_DENIED, AIAccessDeniedException.MESSAGE);
        return null;
    }

    /** The caller has an AI provider it may use (AI ADR-058); a seam for tests, which have no database. */
    protected boolean hasAIAccess(Properties ctx) {
        return CallerContext.call(ctx, () -> MAIProvider.getForUser(ctx, null) != null);
    }
}
