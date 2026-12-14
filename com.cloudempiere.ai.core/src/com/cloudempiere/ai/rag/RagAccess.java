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
import org.compiere.util.CCache;
import org.compiere.util.DB;

/**
 * Whether the logged-in role may read the source of a RAG chunk (CLD-3136). The tenant is filtered in SQL; this
 * checks the role, the way the record itself would be checked:
 * <ul>
 * <li>a chunk with an access rule ({@code rag_access}, written by the dictionary ingestion, ADR-072): the role's access
 * to that window, process or report, form, info window, workflow or table; for a field, column or list value to the
 * window, table or tables it belongs to ({@code access_id}); for a reference or validation rule to the window that
 * maintains them ({@link Rule})</li>
 * <li>a dictionary chunk without a rule, or with a rule this version does not know: not readable, until the next
 * ingestion writes the rule</li>
 * <li>any other table: table access, organization access and record access</li>
 * </ul>
 * A chunk without a source table is shared knowledge and readable. A source the role cannot be checked against is
 * not readable.
 */
public final class RagAccess {

    /** Source type of the dictionary chunks ({@code ADMetadataIngestor}) */
    public static final String DICTIONARY_SOURCE_TYPE = "ad_metadata";

    /** Metadata: the parent a {@link Rule#byParent()} rule checks */
    public static final String ACCESS_ID = "access_id";
    /** Metadata of a field: its column and the column's table, for the role's column access (ADR-067) */
    public static final String COLUMN_ID = "column_id";
    public static final String COLUMN_TABLE_ID = "column_table_id";

    /**
     * The fixed access rules of dictionary chunks (ADR-072): one per dictionary table, stored by name in the chunk's
     * {@code rag_access}. A new kind of object needs a new rule here; a list entry for a table without one is skipped.
     */
    public enum Rule {
        /** window access; read-only access is enough */
        WINDOW("window", "AD_Window", false),
        /** process access; reports are processes too */
        PROCESS("process", "AD_Process", false),
        FORM("form", "AD_Form", false),
        INFO_WINDOW("infowindow", "AD_InfoWindow", false),
        WORKFLOW("workflow", "AD_Workflow", false),
        /** table access for reading */
        TABLE("table", "AD_Table", false),
        /**
         * access to the window of the field's tab ({@code access_id} = AD_Window_ID) and to its column
         * ({@code column_id}, {@code column_table_id})
         */
        FIELD("field", "AD_Field", true),
        /** read access to the column's table ({@code access_id} = AD_Table_ID) and to the column itself */
        COLUMN("column", "AD_Column", true),
        /**
         * read access to a table with a column that uses the list ({@code access_id} = AD_Reference_ID): the role sees
         * the value wherever it can see the column
         */
        LIST_VALUE("listvalue", "AD_Ref_List", true),
        /** access to the window that maintains references (System: Reference) */
        REFERENCE("reference", "AD_Reference", false),
        /** access to the window that maintains validation rules (System: Validation Rules) */
        VALIDATION_RULE("validationrule", "AD_Val_Rule", false);

        private final String id;
        private final String tableName;
        private final boolean byParent;

        Rule(String id, String tableName, boolean byParent) {
            this.id = id;
            this.tableName = tableName;
            this.byParent = byParent;
        }

        /** @return true when the rule checks the object's parent, stored in {@code access_id}, not the object */
        public boolean byParent() {
            return byParent;
        }

        /** @return the name stored in {@code rag_access} */
        public String id() {
            return id;
        }

        /** @return the dictionary table whose objects the rule checks */
        public String tableName() {
            return tableName;
        }

        /** @return the rule of a {@code rag_access} name; null when there is none */
        public static Rule of(String id) {
            for (Rule r : values()) {
                if (r.id.equals(id)) {
                    return r;
                }
            }
            return null;
        }

        /** @return the rule of a dictionary table (case ignored); null when the table has none */
        public static Rule forTable(String tableName) {
            for (Rule r : values()) {
                if (r.tableName.equalsIgnoreCase(tableName == null ? "" : tableName)) {
                    return r;
                }
            }
            return null;
        }

        /**
         * @param id the object, or its parent when {@link #byParent()}
         * @param sourceId the object
         * @param metadata the row's metadata, for the other ids a rule checks
         */
        boolean canRead(MRole role, int id, int sourceId, Map<String, Object> metadata) {
            // null = no access, TRUE = read-write, FALSE = read-only: reading is enough
            switch (this) {
                case WINDOW:
                    return role.getWindowAccess(id) != null;
                case FIELD:
                    int column = integer(metadata.get(COLUMN_ID));
                    int columnTable = integer(metadata.get(COLUMN_TABLE_ID));
                    return role.getWindowAccess(id) != null && column > 0 && columnTable > 0
                        && role.isColumnAccess(columnTable, column, true);
                case COLUMN:
                    return role.isTableAccess(id, true) && role.isColumnAccess(id, sourceId, true);
                case PROCESS:
                    return role.getProcessAccess(id) != null;
                case FORM:
                    return role.getFormAccess(id) != null;
                case INFO_WINDOW:
                    return role.getInfoAccess(id) != null;
                case WORKFLOW:
                    return role.getWorkflowAccess(id) != null;
                case TABLE:
                    return role.isTableAccess(id, true);
                case LIST_VALUE:
                    for (int tableId : tablesUsing(id)) {
                        if (role.isTableAccess(tableId, true)) {
                            return true;
                        }
                    }
                    return false;
                case REFERENCE:
                case VALIDATION_RULE:
                    int window = MTable.get(role.getCtx(), tableName).getAD_Window_ID();
                    return window > 0 && role.getWindowAccess(window) != null;
                default:
                    return false;
            }
        }
    }

    /** Tables with an active column that uses a reference, by AD_Reference_ID */
    private static final CCache<Integer, int[]> TABLES_USING = new CCache<>("AD_Column", "RagAccess.tablesUsing", 100, 60,
        false);

    private RagAccess() {
    }

    /** @return the tables with an active column whose list or table reference is the given reference */
    static int[] tablesUsing(int referenceId) {
        int[] tables = TABLES_USING.get(referenceId);
        if (tables == null) {
            tables = DB.getIDsEx(null, "SELECT DISTINCT AD_Table_ID FROM AD_Column WHERE AD_Reference_Value_ID = ?"
                + " AND IsActive = 'Y' ORDER BY AD_Table_ID", referenceId);
            TABLES_USING.put(referenceId, tables);
        }
        return tables;
    }

    /**
     * @param ctx context of the asking user
     * @param metadata chunk metadata ({@code source_table}, {@code source_id}, {@code ad_org_id}; dictionary chunks
     *            {@code rag_access} and, for a rule that checks the parent, {@code access_id})
     * @return true when the role may read the source
     */
    public static boolean canRead(Properties ctx, Map<String, Object> metadata) {
        String sourceTable = string(metadata.get("source_table"));
        Object ruleName = metadata.get("rag_access");
        boolean dictionary = ruleName != null || DICTIONARY_SOURCE_TYPE.equals(string(metadata.get("source_type")))
            || Rule.forTable(sourceTable) != null;
        if (!dictionary && (sourceTable == null || sourceTable.isEmpty())) {
            return true;
        }
        MRole role = MRole.getDefault(ctx, false);
        if (role == null) {
            return false;
        }
        int sourceId = integer(metadata.get("source_id"));
        if (dictionary) {
            // deny by default: no rule (rows written before ADR-072), an unknown one, or one of another table
            Rule rule = Rule.of(string(ruleName));
            if (rule == null || !rule.tableName().equalsIgnoreCase(sourceTable == null ? "" : sourceTable)
                || sourceId <= 0) {
                return false;
            }
            int accessId = rule.byParent() ? integer(metadata.get(ACCESS_ID)) : sourceId;
            return accessId > 0 && rule.canRead(role, accessId, sourceId, metadata);
        }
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
