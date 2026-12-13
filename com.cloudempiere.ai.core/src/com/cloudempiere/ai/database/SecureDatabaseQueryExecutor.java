/******************************************************************************
 * Product: iDempiere ERP & CRM Smart Business Solution                      *
 * Copyright (C) Cloudempiere, Inc. All Rights Reserved.                     *
 * This program is free software; you can redistribute it and/or modify it   *
 * under the terms version 2 of the GNU General Public License as published  *
 * by the Free Software Foundation. This program is distributed in the hope  *
 * that it will be useful, but WITHOUT ANY WARRANTY; without even the implied*
 * warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.          *
 * See the GNU General Public License for more details.                      *
 * You should have received a copy of the GNU General Public License along   *
 * with this program; if not, write to the Free Software Foundation, Inc.,   *
 * 59 Temple Place, Suite 330, Boston, MA 02111-1307 USA.                    *
 *****************************************************************************/
package com.cloudempiere.ai.database;

import com.cloudempiere.ai.settings.AISettings;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.osgi.service.component.annotations.Component;
import org.compiere.model.AccessSqlParser;
import org.compiere.model.MRole;
import org.compiere.model.MTable;
import org.compiere.model.PO;
import org.compiere.model.Query;
import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.Trx;
import org.json.JSONArray;
import org.json.JSONObject;

import com.cloudempiere.ai.database.dto.ADColumnMeta;
import com.cloudempiere.ai.database.dto.ADTableMeta;
import com.cloudempiere.ai.database.dto.SecureQueryRequest;
import com.cloudempiere.ai.database.dto.SecureQueryResult;
import com.cloudempiere.ai.guardrails.SecurityViolationLog;
import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.util.AuthorisedUserContext;
import com.cloudempiere.ai.model.MAIQueryAudit;

/**
 * Secure database query executor for AI agents
 *
 * <p><b>SECURITY MODEL</b>: AI agents execute queries using a designated
 * AI user account (from AIG_Provider.AD_User_ID) with the logged-in user's
 * role permissions. This provides:
 * <ul>
 *   <li>Clear AI agent identity for audit trails</li>
 *   <li>Role-based permissions inherited from the logged-in user</li>
 *   <li>Separation between AI agent and human user identities</li>
 * </ul>
 *
 * <p><b>KEY PRINCIPLE</b>: If the logged-in user's role cannot access
 * a table/column/record, the AI agent cannot access it either.
 *
 * <p><b>Execution Model</b>:
 * <ul>
 *   <li>Query executes with: AI User ID (from provider) + Logged-in User's Role ID</li>
 *   <li>Permissions checked against logged-in user's role</li>
 *   <li>Audit log records both AI user and initiating user</li>
 * </ul>
 *
 * <p>Security Features:
 * <ul>
 *   <li>Uses logged-in user's MRole for all permission checks</li>
 *   <li>Automatic SQL injection via MRole.addAccessSQL()</li>
 *   <li>Read-only enforcement (SELECT only)</li>
 *   <li>Row limits and query timeout</li>
 *   <li>Comprehensive audit logging with AI user and initiating user tracking</li>
 * </ul>
 *
 * @author Cloudempiere
 * @version 3.0
 */
@Component(service = SecureDatabaseQueryExecutor.class)
public class SecureDatabaseQueryExecutor {

    private static final CLogger log = CLogger.getCLogger(SecureDatabaseQueryExecutor.class);

    /** Default maximum rows to return */


    /** Default query timeout in milliseconds */


    /**
     * Execute a secure database query using AI user with logged-in user's permissions
     *
     * <p><b>CRITICAL</b>: This method executes the query using:
     * <ul>
     *   <li>AI User ID from AIG_Provider.AD_User_ID (who executes the query)</li>
     *   <li>Logged-in User's Role ID from context (what permissions apply)</li>
     * </ul>
     *
     * <p>Security Flow:
     * <ol>
     *   <li>Load AI Provider and get designated AI User ID</li>
     *   <li>Validate AI user exists and is active</li>
     *   <li>Extract logged-in user's role from provided context (ctx)</li>
     *   <li>Validate SQL structure (read-only only)</li>
     *   <li>Get logged-in user's MRole (includes all inherited permissions)</li>
     *   <li>Validate table access using logged-in user's role</li>
     *   <li>Apply MRole.addAccessSQL() with AI user + logged-in role</li>
     *   <li>Apply row limits</li>
     *   <li>Execute query with timeout</li>
     *   <li>Redact sensitive columns</li>
     *   <li>Audit log: record AI user ID, logged-in user ID, and provider ID</li>
     * </ol>
     *
     * @param request Query request with user's context and AI provider info
     * @return Query result with data and metadata
     * @throws SecurityException if access is denied or AI user not configured
     */
    public SecureQueryResult executeQuery(SecureQueryRequest request) {

        long startTime = System.currentTimeMillis();
        SecureQueryResult result = new SecureQueryResult();

        // Variables for audit logging (need to be accessible in catch blocks)
        Properties ctx = request.getCtx();
        int loggedInUserId = Env.getAD_User_ID(ctx);
        int aiUserId = -1;

        try {
            // CLD-2432: ADR-007 guards the query with the requesting user's tenant and role; without a login in ctx
            // they would read as 0, i.e. the System tenant and the System Administrator role
            if (!AuthorisedUserContext.hasLogin(ctx)) {
                throw new SecurityException("AI query without an authorised user: the context has no tenant, role or user");
            }

            // 1. Load AI Provider and get designated AI User
            MAIProvider provider = new MAIProvider(ctx, request.getProviderId(), null);
            if (provider.get_ID() == 0) {
                throw new SecurityException("AI Provider not found: " + request.getProviderId());
            }

            aiUserId = provider.getAD_User_ID();
            if (aiUserId <= 0) {
                throw new SecurityException("AI Provider does not have a designated AI User (AD_User_ID). " +
                    "Please configure an AI user account for this provider.");
            }

            // 2. Get logged-in user's information from context
            int loggedInRoleId = Env.getAD_Role_ID(ctx);

            if (loggedInUserId < 0 || loggedInRoleId < 0) {
                throw new SecurityException("Invalid user context - user not authenticated");
            }

            // 3. The rights to apply: the login user's (ADR-007)
            MRole role = callerRights(ctx);
            result.setUserId(aiUserId);
            result.setRoleId(loggedInRoleId);
            result.setRoleName(role.getName());

            log.fine("AI Query - AI User: " + aiUserId + ", Logged-in User: " + loggedInUserId +
                    ", Role: " + loggedInRoleId + " (" + role.getName() + "), Provider: " + request.getProviderId());

            // 4. Validate SQL is read-only (no DML/DDL)
            validateReadOnlySQL(request.getSql());

            // 5. Strip trailing clauses (ORDER BY, GROUP BY, HAVING, LIMIT) first: AccessSqlParser reads everything
            // after FROM as the table list when there is no WHERE, so "FROM C_Order ORDER BY ..." gave table C_Order
            // with alias "ORDER" and the access filter "ORDER.AD_Client_ID" (CLD-2433). addAccessSQL() also needs
            // the SQL without them (step 8).
            String sqlWithoutTrailingClauses = request.getSql();
            TrailingClauses extractedClauses = extractAndStripTrailingClauses(sqlWithoutTrailingClauses);
            if (extractedClauses != null) {
                sqlWithoutTrailingClauses = extractedClauses.sqlWithoutTrailingClauses;
                log.fine("Stripped trailing clauses from SQL: " + extractedClauses.getAllClauses());
            }

            // CLD-2546: only what core's MRole.addAccessSQL secures completely: one table in one SELECT
            CoreSqlScope.assertSecurableByCore(sqlWithoutTrailingClauses);

            // Extract table info (names and aliases) from the query without trailing clauses
            List<TableInfoHolder> tableInfoList = extractTableInfo(sqlWithoutTrailingClauses);

            // Build table names list for audit logging
            List<String> tableNames = new ArrayList<>();
            for (TableInfoHolder info : tableInfoList) {
                tableNames.add(info.getTableName());
            }
            result.setTablesAccessed(tableNames);

            // 6. Validate logged-in user's role has access to all tables in query
            for (TableInfoHolder tableInfo : tableInfoList) {
                String tableName = tableInfo.getTableName();
                int tableId = getTableId(tableName);
                if (tableId <= 0) {
                    String error = "Table not found: " + tableName;
                    auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_Error, error,
                              System.currentTimeMillis() - startTime, loggedInUserId);
                    throw new IllegalArgumentException(error);
                }

                // Check if logged-in user's role allows table access (read-only)
                if (!role.isTableAccess(tableId, true)) { // true = read-only
                    // audited once, in the SecurityException handler below
                    throw new SecurityException("Logged-in user's role does not have access to table: " + tableName);
                }

                // CLD-2546: column access of the role, and sensitive columns only as plain select items
                String columnError = ColumnAccessGuard.check(request.getSql(), tableName, tableInfo.getSynonymOrTableName(),
                    ColumnAccessGuard.hiddenColumns(role, tableId), ColumnAccessGuard.sensitiveColumns(tableId));
                if (columnError != null) {
                    throw new SecurityException(columnError); // audited in the handler below
                }
            }

            // 8. Apply logged-in user's role-based security SQL injection
            // This adds WHERE clauses for client, org, table access, etc.
            // Uses AI user + logged-in user's role for MRole.addAccessSQL()
            // IMPORTANT: Pass alias (synonym) if present, otherwise table name
            // This matches how AccessSqlParser.TableInfo works internally in MRole.addAccessSQL
            TableInfoHolder primaryTable = tableInfoList.get(0);
            String primaryTableForAccess = primaryTable.getSynonymOrTableName();
            log.fine("Primary table for access SQL: " + primaryTableForAccess +
                    " (table: " + primaryTable.getTableName() + ")");

            String securedSQL = role.addAccessSQL(
                sqlWithoutTrailingClauses,
                primaryTableForAccess, // Pass alias if present, otherwise table name
                true,          // Fully qualified
                false          // Read-only mode (less restrictive for SELECT)
            );
            result.setSecuredSQL(securedSQL);

            // 9. Re-apply trailing clauses in correct order: GROUP BY, HAVING, ORDER BY, LIMIT
            if (extractedClauses != null) {
                if (extractedClauses.groupByClause != null) {
                    securedSQL += " " + extractedClauses.groupByClause;
                    log.fine("Re-applied GROUP BY clause");
                }
                if (extractedClauses.havingClause != null) {
                    securedSQL += " " + extractedClauses.havingClause;
                    log.fine("Re-applied HAVING clause");
                }
                if (extractedClauses.orderByClause != null) {
                    securedSQL += " " + extractedClauses.orderByClause;
                    log.fine("Re-applied ORDER BY clause");
                }
            }

            // 10. Apply row limit (use AI-specified limit if present, otherwise default)
            int maxRows;
            if (extractedClauses != null && extractedClauses.limitValue > 0) {
                // Use the limit from AI-generated SQL
                maxRows = extractedClauses.limitValue;
                log.fine("Using AI-specified limit: " + maxRows);
            } else if (request.getMaxRows() > 0) {
                // Use request-specified limit
                maxRows = request.getMaxRows();
            } else {
                // Use default limit
                maxRows = AISettings.queryMaxRows(Env.getAD_Client_ID(ctx));
            }
            securedSQL = applyRowLimit(securedSQL, maxRows);

            // 9. Execute query with timeout
            executeWithTimeout(ctx, securedSQL,
                             request.getTimeoutMs() > 0 ?
                             request.getTimeoutMs() : timeoutMs(ctx),
                             result);

            // 10. Redact sensitive columns based on logged-in user's role column access
            redactSensitiveColumns(result, role);

            // 11. Audit log success
            result.setStatus(MAIQueryAudit.AIGQUERYSTATUS_Success);
            result.setTotalExecutionTimeMs(System.currentTimeMillis() - startTime);
            auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_Success, null,
                      result.getTotalExecutionTimeMs(), loggedInUserId);

        } catch (SecurityException e) {
            result.setStatus(MAIQueryAudit.AIGQUERYSTATUS_PermissionDenied);
            result.setErrorMessage(e.getMessage());
            result.setTotalExecutionTimeMs(System.currentTimeMillis() - startTime);
            log.log(Level.WARNING, "Security violation in AI query", e);
            int auditId = auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_PermissionDenied, e.getMessage(),
                    result.getTotalExecutionTimeMs(), loggedInUserId);
            // ADR-048: the refusal for the security admin, linked to the query's log row (CLD-2546)
            SecurityViolationLog.record(request.getCtx(), request.getProviderId(), SecurityViolationLog.QUERY,
                SecurityViolationLog.QUERY_DENIED, e.getMessage(), auditId);
            throw e;

        } catch (RejectedQueryException e) {
            // CLD-2427: the model's SQL is wrong, not the system: hand the database's message back as a failed
            // result so the model can correct the query
            result.setStatus(MAIQueryAudit.AIGQUERYSTATUS_Error);
            result.setErrorMessage(e.getMessage());
            result.setTotalExecutionTimeMs(System.currentTimeMillis() - startTime);
            log.warning("AI query rejected by the database: " + e.getMessage());
            auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_Error, e.getMessage(),
                      result.getTotalExecutionTimeMs(), loggedInUserId);

        } catch (Exception e) {
            result.setStatus(MAIQueryAudit.AIGQUERYSTATUS_Error);
            result.setErrorMessage(e.getMessage());
            result.setTotalExecutionTimeMs(System.currentTimeMillis() - startTime);
            log.log(Level.SEVERE, "Error executing AI query", e);
            auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_Error, e.getMessage(),
                      result.getTotalExecutionTimeMs(), loggedInUserId);
            throw new RuntimeException("Query execution failed", e);
        }

        return result;
    }

    /** Suffix of the field that carries a referenced record's name, e.g. {@code C_BPartner_ID.name} */
    public static final String NAME_SUFFIX = ".name";

    /**
     * The structured data tool (CLD-3143, ADR-068): reads one table through iDempiere's {@link Query} with the
     * caller's role access filter. The WHERE clause comes from {@link StructuredRead}, built from the dictionary with
     * every value as a bind parameter; no SQL text of the model is used.
     *
     * <p>Rights and audit as in {@link #executeQuery}: the login user's role (ADR-007); table and column access of
     * the role; sensitive values redacted; every read in AIG_QueryAudit; a refusal also in AIG_SecurityViolation.
     * Each selected foreign key also gets the referenced record's name ({@code <column>.name}), read with the same
     * access filter, so the model needs no second query for names (CLD-2435).
     *
     * @param request      context, provider and purpose; its SQL is set to the query read, for the audit
     * @param table        the table's metadata (all columns)
     * @param columns      columns to return; empty = all the role may read
     * @param filters      filters, all must hold
     * @param order        {@code Column [ASC|DESC]} items
     * @param maxRows      rows to return
     * @param visibleTable a table's metadata as the caller's role sees it, null when it may not read it
     * @return the rows; a failed result with the message when the request was wrong (the model can correct it)
     * @throws SecurityException when the role may not read the table or a named column (audited)
     */
    public SecureQueryResult readTable(SecureQueryRequest request, ADTableMeta table, List<String> columns,
            List<StructuredRead.Filter> filters, List<String> order, Integer maxRows,
            Function<String, ADTableMeta> visibleTable) {
        long startTime = System.currentTimeMillis();
        SecureQueryResult result = new SecureQueryResult();
        Properties ctx = request.getCtx();
        int loggedInUserId = Env.getAD_User_ID(ctx);
        if (request.getSql() == null) {
            request.setSql("readTable " + table.getTableName());
        }
        List<String> tables = new ArrayList<>();
        tables.add(table.getTableName());
        result.setTablesAccessed(tables);
        try {
            if (!AuthorisedUserContext.hasLogin(ctx)) {
                throw new SecurityException("AI query without an authorised user: the context has no tenant, role or user");
            }
            MAIProvider provider = new MAIProvider(ctx, request.getProviderId(), null);
            if (provider.get_ID() == 0) {
                throw new SecurityException("AI Provider not found: " + request.getProviderId());
            }
            if (provider.getAD_User_ID() <= 0) {
                throw new SecurityException("AI Provider does not have a designated AI User (AD_User_ID). " +
                    "Please configure an AI user account for this provider.");
            }
            MRole role = callerRights(ctx);
            result.setUserId(provider.getAD_User_ID());
            result.setRoleId(role.getAD_Role_ID());
            result.setRoleName(role.getName());

            int tableId = table.getAdTableId();
            if (!role.isTableAccess(tableId, true)) {
                throw new SecurityException("Logged-in user's role does not have access to table: " + table.getTableName());
            }
            StructuredRead read = StructuredRead.plan(table, ColumnAccessGuard.hiddenColumns(role, tableId),
                ColumnAccessGuard.sensitiveColumns(tableId), columns, filters, order, maxRows,
                AISettings.readTableDefaultRows(Env.getAD_Client_ID(ctx)), AISettings.readTableMaxRows(Env.getAD_Client_ID(ctx)));
            request.setSql(read.describe());

            Query query = new Query(ctx, MTable.get(ctx, tableId),
                    read.getWhereClause().isEmpty() ? null : read.getWhereClause(), null)
                .setParameters(read.getParameters())
                .setApplyAccessFilter(true, false)
                .selectColumns(read.getSelectColumns().toArray(new String[0]))
                .setPageSize(read.getMaxRows())
                .setQueryTimeout(AISettings.queryTimeoutSeconds(Env.getAD_Client_ID(ctx)));
            if (!read.getOrderBy().isEmpty()) {
                query.setOrderBy(read.getOrderBy());
            }
            result.setSecuredSQL(query.getSQL());
            List<PO> records = query.list();

            JSONArray columnNames = new JSONArray();
            read.getSelectColumns().forEach(columnNames::put);
            JSONArray rows = new JSONArray();
            for (PO record : records) {
                JSONObject row = new JSONObject();
                for (String column : read.getSelectColumns()) {
                    row.put(column, read.getRedacted().contains(column) ? "***REDACTED***" : jsonValue(record.get_Value(column)));
                }
                rows.put(row);
            }
            try {
                addReferenceNames(ctx, table, read, rows, visibleTable);
            } catch (RuntimeException e) {
                // names are extra: the rows stand without them
                log.warning("AI structured read: names of referenced records not read: " + e.getMessage());
            }

            result.setColumns(columnNames);
            result.setRows(rows);
            result.setRowCount(rows.length());
            result.setStatus(MAIQueryAudit.AIGQUERYSTATUS_Success);
            result.setTotalExecutionTimeMs(System.currentTimeMillis() - startTime);
            auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_Success, null, result.getTotalExecutionTimeMs(),
                loggedInUserId);
        } catch (SecurityException e) {
            result.setStatus(MAIQueryAudit.AIGQUERYSTATUS_PermissionDenied);
            result.setErrorMessage(e.getMessage());
            result.setTotalExecutionTimeMs(System.currentTimeMillis() - startTime);
            log.log(Level.WARNING, "Security violation in AI structured read", e);
            int auditId = auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_PermissionDenied, e.getMessage(),
                result.getTotalExecutionTimeMs(), loggedInUserId);
            SecurityViolationLog.record(ctx, request.getProviderId(), SecurityViolationLog.QUERY,
                SecurityViolationLog.QUERY_DENIED, e.getMessage(), auditId);
            throw e;
        } catch (IllegalArgumentException e) {
            // the model's request is wrong (unknown column, operator or value): it can correct it
            result.setStatus(MAIQueryAudit.AIGQUERYSTATUS_Error);
            result.setErrorMessage(e.getMessage());
            result.setTotalExecutionTimeMs(System.currentTimeMillis() - startTime);
            auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_Error, e.getMessage(),
                result.getTotalExecutionTimeMs(), loggedInUserId);
        } catch (Exception e) {
            result.setStatus(MAIQueryAudit.AIGQUERYSTATUS_Error);
            result.setTotalExecutionTimeMs(System.currentTimeMillis() - startTime);
            String rejected = databaseRejection(e);
            if (rejected != null) {
                // the database refused a value or comparison (e.g. a text too long): the model can correct the call
                result.setErrorMessage(rejected);
                log.warning("AI structured read rejected by the database: " + rejected);
                auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_Error, rejected,
                    result.getTotalExecutionTimeMs(), loggedInUserId);
                return result;
            }
            result.setErrorMessage(e.getMessage());
            log.log(Level.SEVERE, "Error executing AI structured read", e);
            auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_Error, e.getMessage(),
                result.getTotalExecutionTimeMs(), loggedInUserId);
            throw new RuntimeException("Query execution failed", e);
        }
        return result;
    }

    /**
     * Adds {@code <column>.name} to every row for each selected foreign key: one {@link Query} per referenced table,
     * with the role's access filter. A referenced table the role may not read, or one without a single key column
     * or name columns, gives no names.
     */
    private static void addReferenceNames(Properties ctx, ADTableMeta table, StructuredRead read, JSONArray rows,
            Function<String, ADTableMeta> visibleTable) {
        for (String column : read.getSelectColumns()) {
            ADColumnMeta col = table.getColumn(column);
            String target = col != null ? col.getForeignTable() : null;
            if (target == null || read.getRedacted().contains(column)) {
                continue;
            }
            ADTableMeta targetMeta = visibleTable.apply(target);
            MTable targetTable = targetMeta != null ? MTable.get(ctx, targetMeta.getAdTableId()) : null;
            if (targetTable == null || targetTable.getKeyColumns() == null || targetTable.getKeyColumns().length != 1) {
                continue;
            }
            List<String> nameColumns = new ArrayList<>();
            for (String name : targetMeta.getIdentifierColumns()) {
                if (!ColumnAccessGuard.isSensitive(name)) {
                    nameColumns.add(name);
                }
            }
            LinkedHashSet<Integer> ids = new LinkedHashSet<>();
            for (int i = 0; i < rows.length(); i++) {
                Object id = rows.getJSONObject(i).opt(column);
                if (id instanceof Number && ((Number) id).intValue() >= 0) {
                    ids.add(((Number) id).intValue());
                }
            }
            if (nameColumns.isEmpty() || ids.isEmpty()) {
                continue;
            }
            String key = targetTable.getKeyColumns()[0];
            StringBuilder in = new StringBuilder(key).append(" IN (");
            for (int i = 0; i < ids.size(); i++) {
                in.append(i == 0 ? "?" : ",?");
            }
            List<String> select = new ArrayList<>();
            select.add(key);
            select.addAll(nameColumns);
            List<PO> referenced = new Query(ctx, targetTable, in.append(')').toString(), null)
                .setParameters(new ArrayList<Object>(ids))
                .setApplyAccessFilter(true, false)
                .selectColumns(select.toArray(new String[0]))
                .setQueryTimeout(AISettings.queryTimeoutSeconds(Env.getAD_Client_ID(ctx)))
                .list();
            Map<Integer, String> names = new HashMap<>();
            for (PO po : referenced) {
                List<String> parts = new ArrayList<>();
                for (String name : nameColumns) {
                    Object value = po.get_Value(name);
                    if (value != null && !value.toString().isBlank()) {
                        parts.add(value.toString());
                    }
                }
                names.put(po.get_ValueAsInt(key), String.join(" ", parts));
            }
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.getJSONObject(i);
                Object id = row.opt(column);
                if (id instanceof Number && names.containsKey(((Number) id).intValue())) {
                    row.put(column + NAME_SUFFIX, names.get(((Number) id).intValue()));
                }
            }
        }
    }

    /** A PO value as JSON: numbers as numbers, Yes/No as Y/N, dates as text (without a midnight time) */
    static Object jsonValue(Object value) {
        if (value == null) {
            return JSONObject.NULL;
        }
        if (value instanceof Boolean) {
            return ((Boolean) value) ? "Y" : "N";
        }
        if (value instanceof Timestamp) {
            String text = value.toString();
            return text.endsWith(" 00:00:00.0") ? text.substring(0, 10) : text.replaceFirst("\\.0$", "");
        }
        if (value instanceof BigDecimal || value instanceof Number) {
            return value;
        }
        return value.toString();
    }

    /**
     * The database refused the AI-written SQL itself; {@link #executeQuery} turns it into a failed result.
     */
    private static final class RejectedQueryException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        RejectedQueryException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Returns the database's message when it refused the SQL itself, so the model can fix the query: SQLState
     * class 42 (syntax error, unknown column or table), 22 (data exception) or 21 (cardinality violation).
     * Connection failures, timeouts, 42501 (insufficient privilege) and other errors return null and stay
     * system errors.
     *
     * @param error exception thrown while executing the query
     * @return first line of the database message (without the "Position" of the rewritten SQL), or null
     */
    public static String databaseRejection(Throwable error) {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof java.sql.SQLException) {
                String state = ((java.sql.SQLException) t).getSQLState();
                if (state != null && !"42501".equals(state)
                        && (state.startsWith("42") || state.startsWith("22") || state.startsWith("21"))) {
                    String message = t.getMessage() != null ? t.getMessage().trim() : state;
                    int eol = message.indexOf('\n');
                    return eol > 0 ? message.substring(0, eol).trim() : message;
                }
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return null;
    }

    /**
     * Audit a query that was rejected before execution (e.g. schema pre-validation failure).
     * Called by ERPTools for rejections that never reach {@link #executeQuery(SecureQueryRequest)}.
     */
    public void auditRejectedQuery(SecureQueryRequest request, String errorMessage, long executionTimeMs) {
        SecureQueryResult result = new SecureQueryResult();
        result.setStatus(MAIQueryAudit.AIGQUERYSTATUS_Error);
        result.setErrorMessage(errorMessage);
        result.setTotalExecutionTimeMs(executionTimeMs);

        int loggedInUserId = -1;
        if (request.getCtx() != null) {
            loggedInUserId = Env.getAD_User_ID(request.getCtx());
        }

        auditQuery(request, result, MAIQueryAudit.AIGQUERYSTATUS_Error,
                errorMessage, executionTimeMs, loggedInUserId);
    }

    /**
     * Validate SQL is a single read-only SELECT. This is the second layer; the first is the read-only transaction
     * in {@link #executeWithTimeout}. The rules live in {@link ReadOnlySqlValidator} so they can be tested on their own.
     */
    private void validateReadOnlySQL(String sql) {
        ReadOnlySqlValidator.validate(sql);
    }

    /**
     * Table information holder with table name and optional alias
     * <p>
     * This mirrors the concept from {@link AccessSqlParser.TableInfo} to properly
     * support table aliases when calling {@link MRole#addAccessSQL}.
     */
    private static class TableInfoHolder {
        private final String tableName;
        private final String alias;

        public TableInfoHolder(String tableName, String alias) {
            this.tableName = tableName;
            this.alias = alias;
        }

        public String getTableName() {
            return tableName;
        }

        /**
         * Get the synonym/alias for use with MRole.addAccessSQL
         * @return alias if present, otherwise table name
         */
        public String getSynonymOrTableName() {
            if (alias != null && !alias.isEmpty()) {
                return alias;
            }
            return tableName;
        }

        @Override
        public String toString() {
            if (alias != null && !alias.isEmpty()) {
                return tableName + "=" + alias;
            }
            return tableName;
        }
    }

    /**
     * Extract table information from SQL query using iDempiere's parser
     * <p>
     * Returns table info with both table names and aliases.
     * Filters out aliases, column names, and other non-table identifiers.
     * Only returns actual iDempiere table names that exist in AD_Table.
     *
     * @param sql SQL query to parse
     * @return list of TableInfoHolder with table names and aliases
     */
    private List<TableInfoHolder> extractTableInfo(String sql) {
        List<TableInfoHolder> tables = new ArrayList<>();

        try {
            // Use iDempiere's AccessSqlParser
            AccessSqlParser parser = new AccessSqlParser(sql);

            // Get the main SQL statement index
            int mainIndex = parser.getMainSqlIndex();
            if (mainIndex >= 0) {
                // Get table info for the main SQL statement
                AccessSqlParser.TableInfo[] tableInfo = parser.getTableInfo(mainIndex);
                if (tableInfo != null) {
                    for (AccessSqlParser.TableInfo info : tableInfo) {
                        String tableName = info.getTableName();
                        if (tableName != null && tableName.trim().length() > 0) {
                            // Remove any parentheses or function wrappers
                            tableName = tableName.trim();
                            if (tableName.startsWith("(")) {
                                tableName = tableName.substring(1);
                            }
                            if (tableName.endsWith(")")) {
                                tableName = tableName.substring(0, tableName.length() - 1);
                            }
                            tableName = tableName.trim();

                            // CLD-2546: every table must be in the Application Dictionary (case-insensitive), so the
                            // role's table access can be checked. Skipping unknown or lowercase names left them unchecked
                            // (JOIN ad_authorizationtoken, JOIN pg_stat_activity).
                            if (tableName.isEmpty()) {
                                continue;
                            }
                            if (getTableId(tableName) <= 0) {
                                throw new SecurityException("Table not in the Application Dictionary: " + tableName);
                            }
                            {
                                // Get the alias/synonym from parser
                                String alias = info.getSynonym();
                                tables.add(new TableInfoHolder(tableName, alias));
                                log.fine("Extracted table: " + tableName +
                                        (alias != null && !alias.isEmpty() ? " (alias: " + alias + ")" : ""));
                            }
                        }
                    }
                }
            }

            if (tables.isEmpty()) {
                throw new IllegalArgumentException("No tables found in SQL query");
            }

        } catch (SecurityException | IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            log.log(Level.WARNING, "Error parsing SQL for table names", e);
            throw new IllegalArgumentException("Invalid SQL structure: " + e.getMessage());
        }

        return tables;
    }

    /**
     * Get table ID from table name
     */
    private int getTableId(String tableName) {
        return DB.getSQLValue(null,
            "SELECT AD_Table_ID FROM AD_Table WHERE UPPER(TableName)=?",
            tableName.toUpperCase());
    }

    /**
     * Apply LIMIT/FETCH FIRST clause to SQL
     */
    private String applyRowLimit(String sql, int maxRows) {
        String upperSQL = sql.toUpperCase();

        // Check if LIMIT already exists
        if (upperSQL.contains("LIMIT") || upperSQL.contains("FETCH FIRST")) {
            return sql; // Don't modify existing limits
        }

        // Add database-specific limit clause
        if (DB.isPostgreSQL()) {
            return sql + " LIMIT " + maxRows;
        } else if (DB.isOracle()) {
            return sql + " FETCH FIRST " + maxRows + " ROWS ONLY";
        }

        return sql;
    }

    /**
     * Extract and strip trailing clauses (ORDER BY, GROUP BY, HAVING, LIMIT) from SQL
     * <p>
     * This is critical for proper security injection. MRole.addAccessSQL() appends WHERE/AND
     * conditions, which must come BEFORE ORDER BY, GROUP BY, HAVING, and LIMIT clauses.
     * <p>
     * Process:
     * 1. Strip all trailing clauses
     * 2. Apply MRole.addAccessSQL() to base query
     * 3. Re-apply trailing clauses in correct order: GROUP BY, HAVING, ORDER BY, LIMIT
     *
     * @param sql Original SQL query
     * @return TrailingClauses object containing stripped SQL and clause info, or null if no clauses found
     */
    private TrailingClauses extractAndStripTrailingClauses(String sql) {
        if (sql == null || sql.trim().isEmpty()) {
            return null;
        }

        String trimmedSQL = sql.trim();

        // Remove trailing semicolon if present
        boolean hadSemicolon = trimmedSQL.endsWith(";");
        if (hadSemicolon) {
            trimmedSQL = trimmedSQL.substring(0, trimmedSQL.length() - 1).trim();
        }

        String groupByClause = null;
        String havingClause = null;
        String orderByClause = null;
        String limitClause = null;
        int limitValue = -1;

        // Extract LIMIT/FETCH FIRST (must come last)
        // PostgreSQL: LIMIT N [OFFSET M]
        Pattern limitPattern = Pattern.compile(
            "\\s+LIMIT\\s+(\\d+)(\\s+OFFSET\\s+\\d+)?\\s*$",
            Pattern.CASE_INSENSITIVE
        );
        Matcher limitMatcher = limitPattern.matcher(trimmedSQL);

        if (limitMatcher.find()) {
            limitValue = Integer.parseInt(limitMatcher.group(1));
            limitClause = limitMatcher.group(0).trim();
            trimmedSQL = trimmedSQL.substring(0, limitMatcher.start()).trim();
            log.fine("Extracted LIMIT clause: " + limitClause);
        } else {
            // Oracle: FETCH FIRST N ROWS ONLY
            Pattern fetchPattern = Pattern.compile(
                "\\s+FETCH\\s+FIRST\\s+(\\d+)\\s+ROWS?\\s+ONLY\\s*$",
                Pattern.CASE_INSENSITIVE
            );
            Matcher fetchMatcher = fetchPattern.matcher(trimmedSQL);

            if (fetchMatcher.find()) {
                limitValue = Integer.parseInt(fetchMatcher.group(1));
                limitClause = fetchMatcher.group(0).trim();
                trimmedSQL = trimmedSQL.substring(0, fetchMatcher.start()).trim();
                log.fine("Extracted FETCH FIRST clause: " + limitClause);
            }
        }

        // Extract ORDER BY clause
        // Pattern: ORDER BY ... (everything until end or until GROUP BY/HAVING)
        // Must handle: ORDER BY col1, col2 DESC, col3 ASC
        Pattern orderByPattern = Pattern.compile(
            "\\s+ORDER\\s+BY\\s+[^;]+$",
            Pattern.CASE_INSENSITIVE
        );
        Matcher orderByMatcher = orderByPattern.matcher(trimmedSQL);

        if (orderByMatcher.find()) {
            orderByClause = orderByMatcher.group(0).trim();
            trimmedSQL = trimmedSQL.substring(0, orderByMatcher.start()).trim();
            log.fine("Extracted ORDER BY clause: " + orderByClause);
        }

        // Extract HAVING clause (must come after GROUP BY, before ORDER BY)
        Pattern havingPattern = Pattern.compile(
            "\\s+HAVING\\s+[^;]+$",
            Pattern.CASE_INSENSITIVE
        );
        Matcher havingMatcher = havingPattern.matcher(trimmedSQL);

        if (havingMatcher.find()) {
            havingClause = havingMatcher.group(0).trim();
            trimmedSQL = trimmedSQL.substring(0, havingMatcher.start()).trim();
            log.fine("Extracted HAVING clause: " + havingClause);
        }

        // Extract GROUP BY clause (must come before HAVING and ORDER BY)
        Pattern groupByPattern = Pattern.compile(
            "\\s+GROUP\\s+BY\\s+[^;]+$",
            Pattern.CASE_INSENSITIVE
        );
        Matcher groupByMatcher = groupByPattern.matcher(trimmedSQL);

        if (groupByMatcher.find()) {
            groupByClause = groupByMatcher.group(0).trim();
            trimmedSQL = trimmedSQL.substring(0, groupByMatcher.start()).trim();
            log.fine("Extracted GROUP BY clause: " + groupByClause);
        }

        // If we extracted any clause, return the result
        if (groupByClause != null || havingClause != null || orderByClause != null || limitClause != null) {
            return new TrailingClauses(
                trimmedSQL,
                groupByClause,
                havingClause,
                orderByClause,
                limitClause,
                limitValue
            );
        }

        return null;
    }

    /**
     * Helper class to hold extracted trailing clause information
     */
    private static class TrailingClauses {
        public final String sqlWithoutTrailingClauses;
        public final String groupByClause;
        public final String havingClause;
        public final String orderByClause;
        public final String limitClause;
        public final int limitValue;

        public TrailingClauses(
            String sqlWithoutTrailingClauses,
            String groupByClause,
            String havingClause,
            String orderByClause,
            String limitClause,
            int limitValue
        ) {
            this.sqlWithoutTrailingClauses = sqlWithoutTrailingClauses;
            this.groupByClause = groupByClause;
            this.havingClause = havingClause;
            this.orderByClause = orderByClause;
            this.limitClause = limitClause;
            this.limitValue = limitValue;
        }

        /**
         * Get all clauses concatenated (for logging)
         */
        public String getAllClauses() {
            StringBuilder sb = new StringBuilder();
            if (groupByClause != null) sb.append(groupByClause).append(" ");
            if (havingClause != null) sb.append(havingClause).append(" ");
            if (orderByClause != null) sb.append(orderByClause).append(" ");
            if (limitClause != null) sb.append(limitClause);
            return sb.toString().trim();
        }
    }

    /**
     * Execute query with timeout
     */
    private void executeWithTimeout(
        Properties ctx,
        String sql,
        int timeoutMs,
        SecureQueryResult result
    ) {
        PreparedStatement pstmt = null;
        ResultSet rs = null;
        Trx trx = null;

        try {
            // CLD-2355: run the query in a read-only transaction, so the DATABASE refuses any change (hengsin). This is
            // the primary protection; validateReadOnlySQL is only a second layer. Fail closed: if the transaction
            // cannot be made read-only, the query is not run at all (never fall back to the shared autocommit connection).
            trx = Trx.get(Trx.createTrxName("AIQuery"), true);
            java.sql.Connection conn = trx.getConnection();
            if (conn == null) {
                throw new IllegalStateException("No database connection for a read-only transaction");
            }
            conn.setReadOnly(true); // must come before the first statement of the transaction
            if (!conn.isReadOnly()) {
                throw new IllegalStateException("The database connection did not accept read-only mode");
            }

            pstmt = DB.prepareStatement(sql, trx.getTrxName());
            pstmt.setQueryTimeout(timeoutMs / 1000); // Convert to seconds

            long queryStartTime = System.currentTimeMillis();
            rs = pstmt.executeQuery();
            long queryEndTime = System.currentTimeMillis();

            result.setQueryExecutionTimeMs(queryEndTime - queryStartTime);

            // Get column metadata
            ResultSetMetaData rsmd = rs.getMetaData();
            int columnCount = rsmd.getColumnCount();

            JSONArray columns = new JSONArray();
            JSONArray columnTypes = new JSONArray();

            for (int i = 1; i <= columnCount; i++) {
                columns.put(rsmd.getColumnName(i));
                columnTypes.put(rsmd.getColumnTypeName(i));
            }

            result.setColumns(columns);
            result.setColumnTypes(columnTypes);

            // Get rows
            JSONArray rows = new JSONArray();
            int rowCount = 0;

            while (rs.next()) {
                JSONObject row = new JSONObject();
                for (int i = 1; i <= columnCount; i++) {
                    String columnName = rsmd.getColumnName(i);
                    Object value = rs.getObject(i);
                    row.put(columnName, value != null ? value.toString() : null);
                }
                rows.put(row);
                rowCount++;
            }

            result.setRows(rows);
            result.setRowCount(rowCount);

        } catch (java.sql.SQLTimeoutException e) {
            throw new RuntimeException("Query timeout exceeded", e);
        } catch (Exception e) {
            String rejection = databaseRejection(e);
            if (rejection != null) {
                throw new RejectedQueryException(rejection, e);
            }
            throw new RuntimeException("Query execution failed: " + e.getMessage(), e);
        } finally {
            DB.close(rs, pstmt);
            if (trx != null) {
                // nothing to keep: end the read-only transaction; Trx.close() puts the connection back with readOnly=false
                trx.rollback();
                trx.close();
            }
        }
    }

    /**
     * Redact sensitive columns based on role's column access and patterns
     */
    private void redactSensitiveColumns(SecureQueryResult result, MRole role) {
        JSONArray columns = result.getColumns();
        JSONArray rows = result.getRows();

        if (columns == null || rows == null) {
            return;
        }

        // Find columns to redact
        List<Integer> redactIndices = new ArrayList<>();
        for (int i = 0; i < columns.length(); i++) {
            String colName = columns.getString(i);
            if (ColumnAccessGuard.isSensitive(colName)) {
                redactIndices.add(i);
                log.fine("Redacting sensitive column: " + colName);
            }
        }

        // Redact sensitive values in all rows
        for (int i = 0; i < rows.length(); i++) {
            JSONObject row = rows.getJSONObject(i);
            for (int redactIdx : redactIndices) {
                String colName = columns.getString(redactIdx);
                if (row.has(colName)) {
                    row.put(colName, "***REDACTED***");
                }
            }
        }
    }

    /**
     * Audit log the query execution
     *
     * <p>Records:
     * <ul>
     *   <li>The AI user who executed the query (AD_User_ID from provider)</li>
     *   <li>The logged-in user who initiated the request (CreatedBy)</li>
     *   <li>The logged-in user's role used for permissions (AD_Role_ID)</li>
     *   <li>The AI provider (AIG_Provider_ID)</li>
     * </ul>
     */
    private int auditQuery(
        SecureQueryRequest request,
        SecureQueryResult result,
        String status,
        String errorMessage,
        long executionTimeMs,
        int loggedInUserId
    ) {
        try {
            Properties ctx = request.getCtx();
            int aiUserId = result.getUserId() > 0 ? result.getUserId() : loggedInUserId; // AI user from result - fallback to logged in user
            int roleId = result.getRoleId(); // Logged-in user's role from result

            // Create audit record using MAIQueryAudit model
            // CreatedBy will be the logged-in user, AD_User_ID will be the AI user
            MAIQueryAudit audit = new MAIQueryAudit(ctx, 0, null);

            // Set required fields
            audit.setAIG_Provider_ID(request.getProviderId());
            audit.setAD_User_ID(aiUserId); // AI user who executed the query
            audit.setAD_Role_ID(roleId); // Logged-in user's role
            audit.setAIGQuerySQL(request.getSql());
            audit.setAIGQueryStatus(status);

            // Set optional fields
            if (result.getSecuredSQL() != null) {
                audit.setAIGSecuredSQL(result.getSecuredSQL());
            }
            if (request.getQueryPurpose() != null) {
                audit.setAIGQueryPurpose(request.getQueryPurpose());
            }
            if (request.getContextType() != null) {
                audit.setAIGContextType(request.getContextType());
            }
            if (errorMessage != null) {
                audit.setAIGErrorMessage(errorMessage);
                audit.setAIGPermissionDeniedReason(errorMessage);
            }
            audit.setAIGRowCount(result.getRowCount());
            audit.setAIGExecutionTimeMs((int) executionTimeMs);
            if (result.getTablesAccessed() != null) {
                audit.setAIGTablesAccessed(String.join(", ", result.getTablesAccessed()));
            }

            // Save the audit record (CreatedBy will be set automatically to logged-in user from ctx)
            audit.saveEx();

            log.fine("AI Query Audit: " + status +
                    " | AI User: " + aiUserId +
                    " | Logged-in User: " + loggedInUserId +
                    " | Role: " + roleId +
                    " | Provider: " + request.getProviderId() +
                    " | Tables: " + result.getTablesAccessed() +
                    " | Rows: " + result.getRowCount() +
                    " | Time: " + executionTimeMs + "ms");
            return audit.getAIG_QueryAudit_ID();

        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to audit AI query", e);
            // Don't fail the main operation due to audit logging failure
            return 0;
        }
    }

    /**
     * The rights the AI works with (ADR-007): the provider's AI user (AIG_Provider.AD_User_ID) executes and is audited,
     * and it inherits the login user's rights: that user's role and user-dependent rules (user org access, personal
     * and private records), as in the UI. The one place this is decided; the schema tools use it too (CLD-2546).
     *
     * @param ctx the login user's context
     * @return the login user's role
     */
    public static MRole callerRights(Properties ctx) {
        return MRole.get(ctx, Env.getAD_Role_ID(ctx), Env.getAD_User_ID(ctx), false);
    }


    /** Milliseconds one AI query may run: AIG_QUERY_TIMEOUT_SECONDS of the caller's tenant */
    private static int timeoutMs(Properties ctx) {
        return AISettings.queryTimeoutSeconds(Env.getAD_Client_ID(ctx)) * 1000;
    }
}
