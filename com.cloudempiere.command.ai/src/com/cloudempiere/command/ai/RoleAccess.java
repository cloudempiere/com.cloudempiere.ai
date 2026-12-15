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

import org.compiere.model.MRole;
import org.compiere.model.MTable;
import org.compiere.util.Env;
import org.compiere.util.Util;

import com.cloudempiere.command.ICommand;

/**
 * Whether to list a command for the caller: the role may write every table the command declares, the check the
 * dispatcher makes first. The listing only hides what would be refused (AI ADR-064 decision 1: tools a caller may not
 * use are never listed); the dispatcher stays the one that decides.
 */
final class RoleAccess {

    private RoleAccess() {
    }

    static boolean mayRun(Properties ctx, ICommand command) {
        int roleId = id(ctx, Env.AD_ROLE_ID);
        int userId = id(ctx, Env.AD_USER_ID);
        // no role or user, or not a number: denied, as the dispatcher does (0 is the System role, never a default)
        if (roleId < 0 || userId < 0)
            return false;
        return CallerContext.call(ctx, () -> {
            MRole role = MRole.get(ctx, roleId, userId, false);
            if (role == null || role.getAD_Role_ID() != roleId)
                return false;
            for (String tableName : command.tables()) {
                MTable table = MTable.get(ctx, tableName);
                if (table == null || table.get_ID() <= 0 || !role.isTableAccess(table.getAD_Table_ID(), false))
                    return false;
            }
            return true;
        });
    }

    /** The id in {@code ctx} under {@code name}; -1 when missing or not a number. */
    static int id(Properties ctx, String name) {
        String value = ctx == null ? null : ctx.getProperty(name);
        if (Util.isEmpty(value, true))
            return -1;
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
