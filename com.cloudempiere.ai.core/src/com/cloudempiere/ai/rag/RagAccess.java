/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                       *
 * Copyright (C) 2025 Cloudempiere                                            *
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
package com.cloudempiere.ai.rag;

import java.util.Map;
import java.util.Properties;

import org.compiere.model.MRole;
import org.compiere.model.MTable;

/**
 * Whether the logged-in role may read the source of a RAG chunk (CLD-3136). The tenant is filtered in SQL; this
 * checks the role, the way the record itself would be checked:
 * <ul>
 * <li>{@code AD_Window} / {@code AD_Process}: window or process access</li>
 * <li>{@code AD_Table}: table access</li>
 * <li>any other table: table access, organization access and record access</li>
 * </ul>
 * A chunk without a source table is shared knowledge and readable. A source the role cannot be checked against is
 * not readable.
 */
public final class RagAccess {

    private RagAccess() {
    }

    /**
     * @param ctx context of the asking user
     * @param metadata chunk metadata ({@code source_table}, {@code source_id}, {@code ad_org_id})
     * @return true when the role may read the source
     */
    public static boolean canRead(Properties ctx, Map<String, Object> metadata) {
        String sourceTable = string(metadata.get("source_table"));
        if (sourceTable == null || sourceTable.isEmpty()) {
            return true;
        }
        MRole role = MRole.getDefault(ctx, false);
        if (role == null) {
            return false;
        }
        int sourceId = integer(metadata.get("source_id"));
        switch (sourceTable) {
            case "AD_Window":
                // null = no access, TRUE = read-write, FALSE = read-only: reading is enough
                return sourceId > 0 && role.getWindowAccess(sourceId) != null;
            case "AD_Process":
                return sourceId > 0 && role.getProcessAccess(sourceId) != null;
            case "AD_Table":
                return sourceId > 0 && role.isTableAccess(sourceId, true);
            default:
                int tableId = MTable.getTable_ID(sourceTable);
                if (tableId <= 0 || !role.isTableAccess(tableId, true)) {
                    return false;
                }
                Object org = metadata.get("ad_org_id");
                if (org != null && !role.isOrgAccess(integer(org), false)) {
                    return false;
                }
                return sourceId <= 0 || role.isRecordAccess(tableId, sourceId, true);
        }
    }

    private static String string(Object value) {
        return value == null ? null : value.toString();
    }

    private static int integer(Object value) {
        if (value == null) {
            return -1;
        }
        try {
            return Integer.parseInt(value.toString().trim());
        } catch (NumberFormatException e) {
            return -1;
        }
    }
}
