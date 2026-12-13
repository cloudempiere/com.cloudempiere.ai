package com.cloudempiere.ai.provider.langchain4j;

import com.cloudempiere.ai.settings.AISettings;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.compiere.model.MRole;
import org.compiere.util.CLogger;
import org.compiere.util.Env;
import org.json.JSONArray;
import org.json.JSONObject;

import com.cloudempiere.ai.database.ADSchemaCache;
import com.cloudempiere.ai.database.ColumnAccessGuard;
import com.cloudempiere.ai.database.SecureDatabaseQueryExecutor;
import com.cloudempiere.ai.database.StructuredRead;
import com.cloudempiere.ai.database.dto.ADColumnMeta;
import com.cloudempiere.ai.database.dto.ADTableMeta;
import com.cloudempiere.ai.database.dto.SecureQueryRequest;
import com.cloudempiere.ai.database.dto.SecureQueryResult;
import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.provider.dto.AIStreamCallback;
import com.cloudempiere.ai.provider.langchain4j.tools.ToolHints;

import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.Tool;
import dev.langchain4j.service.tool.ToolErrorHandlerResult;
import dev.langchain4j.service.tool.ToolExecutionErrorHandler;

/**
 * ERP Tools for LangChain4j agents using @Tool annotations.
 *
 * <p>These tools are automatically discovered by LangChain4j AiServices
 * and exposed to the AI model for function calling.
 *
 * <p>All database operations go through SecureDatabaseQueryExecutor
 * which enforces role-based access control.
 *
 * <p>Supports optional streaming callbacks for tool execution events.
 * When a callback is provided, tool start/complete/error events are fired.
 *
 * @author Cloudempiere
 * @version 0.19.0
 * @since ADR-002 LangChain4j Strategic Adoption
 */
public class ERPTools {

    private static final CLogger log = CLogger.getCLogger(ERPTools.class);

    private final SecureDatabaseQueryExecutor executor;
    private final MAIProvider provider;
    private final Properties ctx;

    /** Optional callback for streaming tool events */
    private final AIStreamCallback callback;

    /** The caller's role, for what the schema tools show (CLD-2546); read on first use */
    private MRole role;

    /** Role view per table id: Optional.empty() when the role may not read the table */
    private final Map<Integer, Optional<ADTableMeta>> roleViews = new ConcurrentHashMap<>();

    /** Tracks consecutive queryDatabase failures to suppress intermediate errors from the UI */
    private int queryFailureCount = 0;

    /**
     * Thrown when the query attempts are used up. {@link #TOOL_ERROR_HANDLER} lets it end the agent run; any other
     * tool exception goes back to the model as text.
     */
    public static class QueryAttemptsExhaustedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public QueryAttemptsExhaustedException(String message) {
            super(message);
        }
    }

    /**
     * Tool error handler for agents using ERPTools (CLD-2427). Without one, LangChain4j returns every tool exception
     * to the model as text, so the stop after {@link #MAX_QUERY_FAILURES} failures did not stop anything. Other
     * errors keep LangChain4j's default: the message goes back to the model.
     */
    public static final ToolExecutionErrorHandler TOOL_ERROR_HANDLER = (error, context) -> {
        for (Throwable t = error; t != null; t = t.getCause()) {
            if (t instanceof QueryAttemptsExhaustedException) {
                throw (QueryAttemptsExhaustedException) t;
            }
            if (t.getCause() == t) {
                break;
            }
        }
        String message = error.getMessage();
        return ToolErrorHandlerResult.text(message != null ? message : error.getClass().getName());
    };

    /**
     * Create ERPTools with security context (no streaming callbacks).
     *
     * @param provider AI Provider configuration (for audit logging)
     * @param ctx iDempiere context (contains AD_Client_ID, AD_Org_ID, AD_Role_ID)
     */
    public ERPTools(MAIProvider provider, Properties ctx) {
        this(provider, ctx, null);
    }

    /**
     * Create ERPTools with security context and optional streaming callback.
     *
     * @param provider AI Provider configuration (for audit logging)
     * @param ctx iDempiere context (contains AD_Client_ID, AD_Org_ID, AD_Role_ID)
     * @param callback Optional callback for tool execution events (can be null)
     */
    public ERPTools(MAIProvider provider, Properties ctx, AIStreamCallback callback) {
        this.provider = provider;
        this.ctx = ctx;
        this.executor = new SecureDatabaseQueryExecutor();
        this.callback = callback;
    }

    // ========================================================================
    // Database Query Tools
    // ========================================================================

    /**
     * The structured data tool (CLD-3143, ADR-068): one table through iDempiere's Query with the role's access
     * filter, filters as column, operator and value, values only as bind parameters. The first choice for reading
     * data; {@link #queryDatabase} only for what it cannot do.
     */
    @ToolHints(readOnly = true)
    @Tool("FIRST CHOICE for reading ERP data: rows of ONE iDempiere table, filtered by the user's role. " +
          "Give the table, the columns you need, filters (column, operator, value; all must hold), the order " +
          "(e.g. 'DateOrdered DESC') and the number of rows. Each foreign key column also returns the referenced " +
          "record's name as '<column>.name' (e.g. C_BPartner_ID.name), so no second query is needed for names. " +
          "Dates as yyyy-MM-dd, Yes/No columns as Y or N. Example: table C_Order, columns [DocumentNo, " +
          "DateOrdered, C_BPartner_ID, GrandTotal, DocStatus], filters [{column: IsSOTrx, operator: '=', value: " +
          "'Y'}, {column: DocStatus, operator: in, value: 'CO,CL'}], orderBy ['DateOrdered DESC'], maxRows 10. " +
          "The document type of an order or invoice is C_DocTypeTarget_ID (C_DocType_ID is 0 until it is processed). " +
          "Use queryDatabase only for what this " +
          "tool cannot do: sums, counts, grouping.")
    public String readTable(
        @P(name = "tableName", value = "Table name, e.g. C_Order") String tableName,
        @P(name = "columns", value = "Columns to return; empty for all columns the role may read", required = false) List<String> columns,
        @P(name = "filters", value = "Filters; all must hold", required = false) List<StructuredRead.Filter> filters,
        @P(name = "orderBy", value = "Order, e.g. ['DateOrdered DESC', 'DocumentNo']", required = false) List<String> orderBy,
        @P(name = "maxRows", value = "Rows to return (default 50, max 500)", required = false) Integer maxRows,
        @P(name = "purpose", value = "Purpose of the read, for the audit log", required = false) String purpose
    ) {
        String toolName = "readTable";
        String args = "{\"tableName\": \"" + tableName + "\", \"filters\": \"" + truncate(String.valueOf(filters), 100)
            + "\"}";
        fireToolStart(toolName, args);
        long startTime = System.currentTimeMillis();

        SecureQueryRequest request = new SecureQueryRequest();
        request.setCtx(ctx);
        request.setProviderId(provider.getAIG_Provider_ID());
        request.setQueryPurpose(purpose != null && !purpose.isBlank() ? purpose : "AI Agent Read: " + tableName);

        ADTableMeta meta = tableName != null ? ADSchemaCache.get().getTableMetadata(tableName.trim()) : null;
        if (meta == null) {
            String tableError = validateTableName(tableName);
            request.setSql("readTable " + tableName);
            executor.auditRejectedQuery(request, tableError, System.currentTimeMillis() - startTime);
            return handleQueryFailure(toolName, tableError, null);
        }

        SecureQueryResult result = executor.readTable(request, meta, columns, filters, orderBy, maxRows,
            this::visibleTable); // a refusal throws SecurityException, audited, and stops the agent
        if (!result.isSuccess()) {
            return handleQueryFailure(toolName, result.getErrorMessage(), null);
        }
        queryFailureCount = 0;
        JSONObject response = new JSONObject();
        response.put("table", meta.getTableName());
        response.put("rows", result.getRows());
        if (result.getRowCount() >= StructuredRead.rowLimit(maxRows, AISettings.readTableDefaultRows(ctx),
                AISettings.readTableMaxRows(ctx))) {
            response.put("more", "There may be more rows: add filters or raise maxRows.");
        }
        String resultStr = response.toString();
        fireToolComplete(toolName, result.getRowCount() + " rows (" + (System.currentTimeMillis() - startTime) + "ms)");
        return resultStr;
    }

    @ToolHints(readOnly = true)
    @Tool("Fallback for what readTable cannot do (sums, counts, grouping): a read-only SQL SELECT on the iDempiere " +
          "database. Prefer readTable to read rows. " +
          "Results are filtered by user's role permissions. Returns JSON array of rows with schemaHints. " +
          "Query standard iDempiere tables directly; tables and columns are checked against the dictionary and an " +
          "error lists the exact columns. Call prepareQuery() only when unsure about a table. " +
          "ONE table per query: JOINs, subqueries and UNION are rejected, because iDempiere secures one table per " +
          "query (CLD-2546). For names of referenced records (schemaHints show e.g. " +
          "'C_BPartner_ID -> C_BPartner (name: Name)') run a second query on that table with the IDs from the " +
          "first result (WHERE C_BPartner_ID IN (...)) or use lookupRecord. " +
          "The document type of an order or invoice is C_DocTypeTarget_ID (C_DocType_ID is 0 until it is " +
          "processed). DocStatus: DR draft, IP in progress, CO completed, CL closed, VO voided, RE reversed. " +
          "Example: SELECT DocumentNo, DateOrdered, C_BPartner_ID, C_DocTypeTarget_ID, GrandTotal, DocStatus " +
          "FROM C_Order ORDER BY Created DESC LIMIT 1, then SELECT C_BPartner_ID, Name FROM C_BPartner " +
          "WHERE C_BPartner_ID IN (<ids>)")
    public String queryDatabase(
        @P(name = "sql", value = "SQL SELECT query to execute") String sql,
        @P(name = "maxRows", value = "Maximum number of rows to return (default 50, max 500)") Integer maxRows,
        @P(name = "purpose", value = "Purpose of the query for audit logging") String purpose
    ) {
        String toolName = "queryDatabase";
        String args = "{\"sql\": \"" + truncate(sql, 100) + "\", \"maxRows\": " + maxRows + "}";

        fireToolStart(toolName, args);
        long startTime = System.currentTimeMillis();

        String switchedOff = freeSqlSwitchedOff(toolName);
        if (switchedOff != null) {
            return switchedOff;
        }

        try {
            SecureQueryRequest request = new SecureQueryRequest();
            request.setCtx(ctx);
            request.setProviderId(provider.getAIG_Provider_ID());
            request.setSql(sql);
            request.setMaxRows(maxRows != null ? Math.min(maxRows, 500) : 50);
            request.setQueryPurpose(purpose != null ? purpose : "AI Agent Query");

            // No forced prepareQuery() round trip (CLD-2435): validateTablesInSql() below checks tables and
            // columns against the dictionary before execution, and errors return the exact columns

            // ADR-060: Validate table names against AD schema cache
            String tableValidationError = validateTablesInSql(sql);
            if (tableValidationError != null) {
                executor.auditRejectedQuery(request, tableValidationError,
                        System.currentTimeMillis() - startTime);
                return handleQueryFailure(toolName, tableValidationError, sql);
            }

            SecureQueryResult result = executor.executeQuery(request);

            if (result.isSuccess()) {
                queryFailureCount = 0; // reset on success
                long elapsed = System.currentTimeMillis() - startTime;
                JSONObject response = new JSONObject();
                response.put("rows", result.getRows());
                JSONObject hints = generateSchemaHints(sql);
                if (hints != null) {
                    response.put("schemaHints", hints);
                }
                String resultStr = response.toString();
                fireToolComplete(toolName, truncate(resultStr, 200) + " (" + elapsed + "ms)");
                return resultStr;
            } else {
                // CLD-2427: the database's own message (e.g. "column pp.x does not exist") plus that table's columns
                String error = enrichDatabaseError(result.getErrorMessage(), sql, this::visibleTable);
                return handleQueryFailure(toolName, error, sql);
            }
        } catch (RuntimeException e) {
            throw e; // terminal failure — let it propagate to stop the agent
        } catch (Exception e) {
            log.warning("Query execution failed: " + e.getMessage());
            return handleQueryFailure(toolName, e.getMessage(), sql);
        }
    }

    /**
     * Handles a queryDatabase failure. Below the threshold: suppresses the error from the UI
     * (logged only) and returns schema hints inline so the LLM can self-correct silently.
     * At the threshold: fires a single user-visible error and throws to terminate the agent.
     */
    private String handleQueryFailure(String toolName, String errorMsg, String sql) {
        queryFailureCount++;
        int maxFailures = AISettings.queryMaxFailures(ctx);
        log.warning("[QUERY-FAIL " + queryFailureCount + "/" + maxFailures + "] " + errorMsg);

        if (queryFailureCount >= maxFailures) {
            String terminalMsg = "Unable to retrieve data after " + maxFailures +
                " attempts. Please rephrase your question or contact support.";
            fireToolError(toolName, terminalMsg); // single visible error to the user
            throw new QueryAttemptsExhaustedException(terminalMsg); // stops the agent (TOOL_ERROR_HANDLER)
        }

        // Transient failure — return error + schema hints to the LLM, but don't surface to UI. Still end the
        // step this attempt started, or the timeline keeps spinning while the retry runs (CLD-2433).
        fireToolComplete(toolName, "corrected, retrying");
        return createErrorResponseWithSchema(errorMsg, sql);
    }

    /**
     * ADR-060 Option C: the exact schema of the tables the LLM intends to query, so it can construct correct SQL
     * without guessing column names. Optional since CLD-2435: queryDatabase() no longer requires it.
     */
    @ToolHints(readOnly = true)
    @Tool("Optional: get the exact columns of tables you are unsure about, with the table and name column each " +
          "reference points to (e.g. 'C_BPartner_ID -> C_BPartner (name: Name)'). Not needed for standard " +
          "iDempiere tables: queryDatabase() validates columns and returns them with any error.")
    public String prepareQuery(
        @P(name = "tableNames", value = "Names of tables you plan to use in the next SQL query") String[] tableNames
    ) {
        String toolName = "prepareQuery";
        String args = "{\"tableNames\": " + Arrays.toString(tableNames) + "}";
        fireToolStart(toolName, args);

        if (tableNames == null || tableNames.length == 0) {
            fireToolError(toolName, "No table names provided");
            return createErrorResponse("No table names provided. Pass the table names you intend to query.");
        }

        ADSchemaCache schemaCache = ADSchemaCache.get();
        JSONObject result = new JSONObject();
        JSONArray preparedArray = new JSONArray();
        JSONArray notFoundArray = new JSONArray();
        JSONObject schemas = new JSONObject();

        for (String tableName : tableNames) {
            if (tableName == null || tableName.isEmpty()) continue;

            ADTableMeta meta = visibleTable(tableName);
            if (meta == null) {
                List<String> suggestions = visibleSuggestions(tableName);
                JSONObject notFound = new JSONObject();
                notFound.put("table", tableName);
                if (!suggestions.isEmpty()) {
                    notFound.put("didYouMean", suggestions.toString());
                }
                notFoundArray.put(notFound);
                continue;
            }

            preparedArray.put(meta.getTableName());

            // Build compact schema: key + FK columns (most useful for JOINs), then others
            JSONObject schema = new JSONObject();
            JSONArray keyAndFk = new JSONArray();
            JSONArray other = new JSONArray();
            for (ADColumnMeta col : meta.getColumns()) {
                if (col.isKey() || col.getForeignTable() != null) {
                    String entry = col.isKey()
                        ? col.getColumnName() + " (PK)"
                        : foreignKeyLabel(col, this::visibleTable);
                    keyAndFk.put(entry);
                } else {
                    other.put(col.getColumnName());
                }
            }
            schema.put("keyAndFkColumns", keyAndFk);
            schema.put("otherColumns", other);
            schemas.put(meta.getTableName(), schema);
        }

        result.put("prepared", preparedArray);
        if (notFoundArray.length() > 0) {
            result.put("notFound", notFoundArray);
        }
        result.put("schemas", schemas);
        result.put("hint", "Use exact column names above when writing SQL. " +
            "One table per query: no JOINs, subqueries or UNION; query related tables separately.");

        log.warning("[PREPARE-QUERY] Tables: " + preparedArray);
        fireToolComplete(toolName, "Prepared " + preparedArray.length() + " tables: " + preparedArray);
        return result.toString(2);
    }

    @ToolHints(readOnly = true)
    @Tool("Look up a specific record by ID from an iDempiere table. " +
          "Returns all accessible columns for the record as JSON. " +
          "For names of records a query returned, prefer one query on the referenced table with WHERE <key> IN (...).")
    public String lookupRecord(
        @P(name = "tableName", value = "Table name (e.g., C_Order, C_BPartner, M_Product)") String tableName,
        @P(name = "recordId", value = "Record ID to look up") int recordId
    ) {
        String toolName = "lookupRecord";
        String args = "{\"tableName\": \"" + tableName + "\", \"recordId\": " + recordId + "}";

        fireToolStart(toolName, args);
        long startTime = System.currentTimeMillis();

        try {
            // Build query for audit trail (before validation so it's recorded on failure too)
            String sql = String.format(
                "SELECT %s FROM %s WHERE %s_ID = %d",
                visibleColumnList(tableName), tableName, tableName, recordId
            );

            SecureQueryRequest request = new SecureQueryRequest();
            request.setCtx(ctx);
            request.setProviderId(provider.getAIG_Provider_ID());
            request.setSql(sql);
            request.setMaxRows(1);
            request.setQueryPurpose("Record lookup: " + tableName + "#" + recordId);

            // ADR-060: Validate table name against AD schema cache
            String tableValidationError = validateTableName(tableName);
            if (tableValidationError != null) {
                executor.auditRejectedQuery(request, tableValidationError,
                        System.currentTimeMillis() - startTime);
                fireToolError(toolName, tableValidationError);
                return createErrorResponse(tableValidationError);
            }

            SecureQueryResult result = executor.executeQuery(request);

            if (result.isSuccess()) {
                String resultStr = result.getRows().toString();
                long elapsed = System.currentTimeMillis() - startTime;
                fireToolComplete(toolName, truncate(resultStr, 200) + " (" + elapsed + "ms)");
                return resultStr;
            } else {
                fireToolError(toolName, result.getErrorMessage());
                return createErrorResponse(result.getErrorMessage());
            }
        } catch (Exception e) {
            log.severe("Record lookup failed: " + e.getMessage());
            fireToolError(toolName, e.getMessage());
            return createErrorResponse(e.getMessage());
        }
    }

    @ToolHints(readOnly = true)
    @Tool("Search for records in an iDempiere table using a WHERE clause. " +
          "Returns matching records as JSON array.")
    public String searchRecords(
        @P(name = "tableName", value = "Table name (e.g., C_Order, C_BPartner)") String tableName,
        @P(name = "whereClause", value = "WHERE clause without 'WHERE' keyword (e.g., \"IsActive='Y' AND Name LIKE '%test%'\")") String whereClause,
        @P(name = "maxRows", value = "Maximum rows to return (default 50)") Integer maxRows
    ) {
        String toolName = "searchRecords";
        String args = "{\"tableName\": \"" + tableName + "\", \"whereClause\": \"" + truncate(whereClause, 50) + "\"}";

        fireToolStart(toolName, args);
        long startTime = System.currentTimeMillis();

        // free WHERE text is free SQL: the same switch as queryDatabase (CLD-2546)
        String switchedOff = freeSqlSwitchedOff(toolName);
        if (switchedOff != null) {
            return switchedOff;
        }

        try {
            // Build query for audit trail (before validation so it's recorded on failure too)
            String sql = String.format("SELECT %s FROM %s WHERE %s", visibleColumnList(tableName), tableName,
                whereClause);

            SecureQueryRequest request = new SecureQueryRequest();
            request.setCtx(ctx);
            request.setProviderId(provider.getAIG_Provider_ID());
            request.setSql(sql);
            request.setMaxRows(maxRows != null ? Math.min(maxRows, 500) : 50);
            request.setQueryPurpose("Search: " + tableName);

            // ADR-060: Validate table name against AD schema cache
            String tableValidationError = validateTableName(tableName);
            if (tableValidationError != null) {
                executor.auditRejectedQuery(request, tableValidationError,
                        System.currentTimeMillis() - startTime);
                fireToolError(toolName, tableValidationError);
                return createErrorResponse(tableValidationError);
            }

            SecureQueryResult result = executor.executeQuery(request);

            if (result.isSuccess()) {
                String resultStr = result.getRows().toString();
                long elapsed = System.currentTimeMillis() - startTime;
                fireToolComplete(toolName, truncate(resultStr, 200) + " (" + elapsed + "ms)");
                return resultStr;
            } else {
                fireToolError(toolName, result.getErrorMessage());
                return createErrorResponse(result.getErrorMessage());
            }
        } catch (Exception e) {
            log.severe("Search failed: " + e.getMessage());
            fireToolError(toolName, e.getMessage());
            return createErrorResponse(e.getMessage());
        }
    }

    // ========================================================================
    // Metadata Tools
    // ========================================================================

    @ToolHints(readOnly = true)
    @Tool("Get metadata about an iDempiere database table including column names, types, and descriptions.")
    public String getTableMetadata(
        @P(name = "tableName", value = "Table name (e.g., C_Order, C_BPartner, M_Product)") String tableName
    ) {
        String toolName = "getTableMetadata";
        String args = "{\"tableName\": \"" + tableName + "\"}";

        fireToolStart(toolName, args);
        long startTime = System.currentTimeMillis();

        try {
            // ADR-060: Use schema cache for fast metadata lookup
            ADSchemaCache schemaCache = ADSchemaCache.get();
            ADTableMeta tableMeta = visibleTable(tableName);

            if (tableMeta == null) {
                // Not in the dictionary, or the role may not read it (CLD-2546): the same answer
                List<String> suggestions = visibleSuggestions(tableName);
                String msg = "Table not found: " + tableName;
                if (!suggestions.isEmpty()) {
                    msg += ". Did you mean: " + suggestions;
                }
                fireToolError(toolName, msg);
                return createErrorResponse(msg);
            }

            JSONObject metadata = new JSONObject();
            metadata.put("tableName", tableMeta.getTableName());
            metadata.put("name", tableMeta.getName());
            metadata.put("description", tableMeta.getDescription());
            metadata.put("isView", tableMeta.isView());
            metadata.put("accessLevel", tableMeta.getAccessLevelDescription());
            metadata.put("usageHint", tableMeta.getUsageHint());

            // Build columns array from cache
            JSONArray columnsArray = new JSONArray();
            for (ADColumnMeta col : tableMeta.getColumns()) {
                JSONObject colJson = new JSONObject();
                colJson.put("columnName", col.getColumnName());
                colJson.put("name", col.getName());
                colJson.put("description", col.getDescription());
                colJson.put("referenceType", col.getReferenceType());
                colJson.put("isMandatory", col.isMandatory());
                colJson.put("isKey", col.isKey());
                colJson.put("fieldLength", col.getFieldLength());
                String fkTable = col.getForeignTable();
                if (fkTable != null) {
                    colJson.put("foreignTable", fkTable);
                }
                columnsArray.put(colJson);
            }
            metadata.put("columns", columnsArray);

            // Add FK relationships summary
            List<ADColumnMeta> fkColumns = tableMeta.getForeignKeyColumns();
            if (!fkColumns.isEmpty()) {
                JSONArray fkArray = new JSONArray();
                for (ADColumnMeta fk : fkColumns) {
                    fkArray.put(fk.getColumnName() + " -> " + fk.getForeignTable());
                }
                metadata.put("foreignKeys", fkArray);
            }

            long elapsed = System.currentTimeMillis() - startTime;
            fireToolComplete(toolName, "Metadata for " + tableName + " (" + elapsed + "ms)");
            return metadata.toString(2);
        } catch (Exception e) {
            log.severe("Metadata lookup failed: " + e.getMessage());
            fireToolError(toolName, e.getMessage());
            return createErrorResponse(e.getMessage());
        }
    }

    @ToolHints(readOnly = true)
    @Tool("List available iDempiere tables that the current user has access to.")
    public String listTables(
        @P(name = "namePattern", value = "Filter by table name pattern (optional, e.g., 'C_%' for client tables)") String namePattern
    ) {
        String toolName = "listTables";
        String args = "{\"namePattern\": \"" + (namePattern != null ? namePattern : "") + "\"}";

        fireToolStart(toolName, args);
        long startTime = System.currentTimeMillis();

        try {
            // ADR-060: Use schema cache for fast table listing
            ADSchemaCache schemaCache = ADSchemaCache.get();
            JSONArray tablesArray = new JSONArray();

            for (ADTableMeta table : schemaCache.getAllTables()) {
                if (!canReadTable(table)) {
                    continue; // CLD-2546: only tables the role may read
                }
                // Apply name pattern filter if provided
                if (namePattern != null && !namePattern.isEmpty()) {
                    // Convert SQL LIKE pattern to regex: % = .*, leave _ as literal
                    String regex = "(?i)" + namePattern.replace("%", ".*");
                    if (!table.getTableName().matches(regex)) {
                        continue;
                    }
                }

                JSONObject tableJson = new JSONObject();
                tableJson.put("tableName", table.getTableName());
                tableJson.put("name", table.getName());
                tableJson.put("description", table.getDescription());
                tableJson.put("isView", table.isView());
                tableJson.put("usageHint", table.getUsageHint());
                tableJson.put("columnCount", table.getColumns().size());
                tablesArray.put(tableJson);
            }

            long elapsed = System.currentTimeMillis() - startTime;
            fireToolComplete(toolName, "Listed " + tablesArray.length() + " tables (" + elapsed + "ms)");
            return tablesArray.toString();
        } catch (Exception e) {
            log.severe("List tables failed: " + e.getMessage());
            fireToolError(toolName, e.getMessage());
            return createErrorResponse(e.getMessage());
        }
    }

    // ========================================================================
    // Business Object Tools
    // ========================================================================

    @ToolHints(readOnly = true)
    @Tool("Get details of a Business Partner (customer/vendor) by ID or search value.")
    public String getBusinessPartner(
        @P(name = "identifier", value = "Business Partner ID or Value (search key)") String identifier
    ) {
        String toolName = "getBusinessPartner";
        String args = "{\"identifier\": \"" + identifier + "\"}";

        fireToolStart(toolName, args);
        long startTime = System.currentTimeMillis();

        try {
            String whereClause;
            try {
                int id = Integer.parseInt(identifier);
                whereClause = "C_BPartner_ID = " + id;
            } catch (NumberFormatException e) {
                whereClause = "Value = '" + identifier.replace("'", "''") + "'";
            }

            String sql = "SELECT C_BPartner_ID, Value, Name, Name2, IsCustomer, IsVendor, " +
                        "IsEmployee, TotalOpenBalance, SO_CreditLimit, SO_CreditUsed " +
                        "FROM C_BPartner WHERE " + whereClause;

            SecureQueryRequest request = new SecureQueryRequest();
            request.setCtx(ctx);
            request.setProviderId(provider.getAIG_Provider_ID());
            request.setSql(sql);
            request.setMaxRows(1);
            request.setQueryPurpose("Business Partner lookup");

            SecureQueryResult result = executor.executeQuery(request);

            if (result.isSuccess()) {
                String resultStr = result.getRows().toString();
                long elapsed = System.currentTimeMillis() - startTime;
                fireToolComplete(toolName, truncate(resultStr, 200) + " (" + elapsed + "ms)");
                return resultStr;
            } else {
                fireToolError(toolName, result.getErrorMessage());
                return createErrorResponse(result.getErrorMessage());
            }
        } catch (Exception e) {
            log.severe("Business Partner lookup failed: " + e.getMessage());
            fireToolError(toolName, e.getMessage());
            return createErrorResponse(e.getMessage());
        }
    }

    @ToolHints(readOnly = true)
    @Tool("Get details of a Product by ID or search value.")
    public String getProduct(
        @P(name = "identifier", value = "Product ID or Value (search key)") String identifier
    ) {
        String toolName = "getProduct";
        String args = "{\"identifier\": \"" + identifier + "\"}";

        fireToolStart(toolName, args);
        long startTime = System.currentTimeMillis();

        try {
            String whereClause;
            try {
                int id = Integer.parseInt(identifier);
                whereClause = "M_Product_ID = " + id;
            } catch (NumberFormatException e) {
                whereClause = "Value = '" + identifier.replace("'", "''") + "'";
            }

            String sql = "SELECT M_Product_ID, Value, Name, Description, ProductType, " +
                        "M_Product_Category_ID, C_UOM_ID, IsSold, IsPurchased, IsStocked " +
                        "FROM M_Product WHERE " + whereClause;

            SecureQueryRequest request = new SecureQueryRequest();
            request.setCtx(ctx);
            request.setProviderId(provider.getAIG_Provider_ID());
            request.setSql(sql);
            request.setMaxRows(1);
            request.setQueryPurpose("Product lookup");

            SecureQueryResult result = executor.executeQuery(request);

            if (result.isSuccess()) {
                String resultStr = result.getRows().toString();
                long elapsed = System.currentTimeMillis() - startTime;
                fireToolComplete(toolName, truncate(resultStr, 200) + " (" + elapsed + "ms)");
                return resultStr;
            } else {
                fireToolError(toolName, result.getErrorMessage());
                return createErrorResponse(result.getErrorMessage());
            }
        } catch (Exception e) {
            log.severe("Product lookup failed: " + e.getMessage());
            fireToolError(toolName, e.getMessage());
            return createErrorResponse(e.getMessage());
        }
    }

    @ToolHints(readOnly = true)
    @Tool("Get details of an Order (Sales or Purchase) by DocumentNo or ID.")
    public String getOrder(
        @P(name = "identifier", value = "Order ID or DocumentNo") String identifier
    ) {
        String toolName = "getOrder";
        String args = "{\"identifier\": \"" + identifier + "\"}";

        fireToolStart(toolName, args);
        long startTime = System.currentTimeMillis();

        try {
            String whereClause;
            try {
                int id = Integer.parseInt(identifier);
                whereClause = "C_Order_ID = " + id;
            } catch (NumberFormatException e) {
                whereClause = "DocumentNo = '" + identifier.replace("'", "''") + "'";
            }

            String sql = "SELECT C_Order_ID, DocumentNo, C_BPartner_ID, DateOrdered, " +
                        "GrandTotal, DocStatus, IsSOTrx, C_DocType_ID " +
                        "FROM C_Order WHERE " + whereClause;

            SecureQueryRequest request = new SecureQueryRequest();
            request.setCtx(ctx);
            request.setProviderId(provider.getAIG_Provider_ID());
            request.setSql(sql);
            request.setMaxRows(1);
            request.setQueryPurpose("Order lookup");

            SecureQueryResult result = executor.executeQuery(request);

            if (result.isSuccess()) {
                String resultStr = result.getRows().toString();
                long elapsed = System.currentTimeMillis() - startTime;
                fireToolComplete(toolName, truncate(resultStr, 200) + " (" + elapsed + "ms)");
                return resultStr;
            } else {
                fireToolError(toolName, result.getErrorMessage());
                return createErrorResponse(result.getErrorMessage());
            }
        } catch (Exception e) {
            log.severe("Order lookup failed: " + e.getMessage());
            fireToolError(toolName, e.getMessage());
            return createErrorResponse(e.getMessage());
        }
    }

    // ========================================================================
    // Helper Methods
    // ========================================================================

    // ========================================================================
    // ADR-060: Schema Cache Validation Helpers
    // ========================================================================

    /**
     * Pattern to extract table names from FROM and JOIN clauses. The word boundary keeps a column like ValidFrom in
     * "SELECT ValidFrom FROM t" from being read as "FROM FROM" (CLD-2427).
     */
    private static final Pattern TABLE_NAME_PATTERN =
        Pattern.compile("\\b(?:FROM|JOIN)\\s+([A-Za-z_][A-Za-z0-9_]*)", Pattern.CASE_INSENSITIVE);

    /**
     * Detects comma-separated table joins combined with ON clauses, e.g.
     * "FROM M_InOut s, C_BPartner bp ON s.C_BPartner_ID = bp.C_BPartner_ID"
     * which is invalid SQL that AccessSqlParser cannot parse.
     * Note: alias may be 1 char (s, t, p) so use [A-Za-z0-9_]* (zero or more after first char).
     */
    private static final Pattern COMMA_JOIN_WITH_ON =
        Pattern.compile(",\\s*[A-Za-z_][A-Za-z0-9_]*(\\s+[A-Za-z_][A-Za-z0-9_]*)?\\s+ON\\b",
                        Pattern.CASE_INSENSITIVE);

    /**
     * Detects ON conditions not wrapped in parentheses, e.g. "JOIN t ON a = b".
     * AccessSqlParser requires "JOIN t ON (a = b)" — it strips ON clauses by finding
     * the closing ')' after ON, so missing parentheses cause "Could not remove ON" errors.
     */
    private static final Pattern ON_WITHOUT_PARENS =
        Pattern.compile("\\bON\\s+(?!\\()", Pattern.CASE_INSENSITIVE);

    /**
     * Extracts table name and optional alias from FROM/JOIN clauses.
     * Handles: FROM Table, FROM Table alias, FROM Table AS alias, JOIN Table alias
     */
    private static final Pattern TABLE_ALIAS_PATTERN =
        Pattern.compile("\\b(?:FROM|JOIN)\\s+([A-Za-z_][A-Za-z0-9_]*)(?:\\s+(?:AS\\s+)?([A-Za-z_][A-Za-z0-9_]*))?",
                        Pattern.CASE_INSENSITIVE);

    /** Matches qualified column references like alias.column or table.column */
    private static final Pattern COLUMN_REF_PATTERN =
        Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)\\.([A-Za-z_][A-Za-z0-9_]*)",
                        Pattern.CASE_INSENSITIVE);

    /**
     * Extract table names from FROM/JOIN clauses in a SQL query.
     */
    private Set<String> extractTableNames(String sql) {
        Set<String> tableNames = new LinkedHashSet<String>();
        if (sql == null) return tableNames;
        Matcher matcher = TABLE_NAME_PATTERN.matcher(sql);
        while (matcher.find()) {
            tableNames.add(matcher.group(1));
        }
        return tableNames;
    }

    /**
     * Validate all table names referenced in a SQL query against the AD schema cache.
     * Extracts table names from FROM and JOIN clauses and checks each one.
     *
     * @param sql SQL query to validate
     * @return error message if any table is invalid, null if all tables are valid
     */
    private String validateTablesInSql(String sql) {
        if (sql == null || sql.isEmpty()) {
            return "SQL query is empty";
        }

        log.warning("[SCHEMA-VALIDATE] SQL: " + truncate(sql, 300));

        // Detect comma-join + ON pattern: invalid SQL that AccessSqlParser cannot handle
        if (COMMA_JOIN_WITH_ON.matcher(sql).find()) {
            String msg = "Invalid JOIN syntax: do not use comma-separated tables with ON clauses. " +
                   "Use explicit JOIN...ON instead, e.g. " +
                   "FROM M_InOut s JOIN C_BPartner bp ON (s.C_BPartner_ID = bp.C_BPartner_ID)";
            log.warning("[SCHEMA-VALIDATE] REJECTED comma-join+ON: " + msg);
            return msg;
        }

        // AccessSqlParser requires ON conditions wrapped in parentheses: JOIN t ON (a = b)
        // It removes ON clauses by finding the closing ')' — without parens it fails with
        // "Could not remove ON" and security filtering is skipped.
        if (ON_WITHOUT_PARENS.matcher(sql).find()) {
            String msg = "ON conditions must be wrapped in parentheses for iDempiere security parsing. " +
                   "Use: JOIN table alias ON (alias.col = other.col), not JOIN table alias ON alias.col = other.col";
            log.warning("[SCHEMA-VALIDATE] REJECTED ON-without-parens: " + msg);
            return msg;
        }

        ADSchemaCache schemaCache = ADSchemaCache.get();
        Set<String> tableNames = new LinkedHashSet<String>();

        Matcher matcher = TABLE_NAME_PATTERN.matcher(sql);
        while (matcher.find()) {
            tableNames.add(matcher.group(1));
        }

        log.warning("[SCHEMA-VALIDATE] Tables found in SQL: " + tableNames);

        if (tableNames.isEmpty()) {
            // No FROM clause — queries like SELECT CURRENT_DATE will crash SecureDatabaseQueryExecutor
            // which requires at least one table for role-based security filtering.
            return "Query has no FROM clause. Use getTableMetadata() to find the right table, " +
                   "then write a SELECT ... FROM <table> query.";
        }

        for (String tableName : tableNames) {
            if (!schemaCache.tableExists(tableName)) {
                List<String> suggestions = visibleSuggestions(tableName);
                StringBuilder msg = new StringBuilder();
                msg.append("Table '").append(tableName).append("' does not exist in the Application Dictionary");
                if (!suggestions.isEmpty()) {
                    msg.append(". Did you mean: ").append(suggestions);
                }
                log.warning("[SCHEMA-VALIDATE] REJECTED unknown table: " + msg);
                return msg.toString();
            }
        }
        log.warning("[SCHEMA-VALIDATE] All tables OK: " + tableNames);

        Map<String, String> aliasToTable = aliasToTable(sql);

        // Validate qualified column references (alias.column or table.column)
        Matcher colMatcher = COLUMN_REF_PATTERN.matcher(sql);
        while (colMatcher.find()) {
            String prefix = colMatcher.group(1);
            String column = colMatcher.group(2);
            String resolvedTable = aliasToTable.get(prefix.toUpperCase());
            if (resolvedTable == null) continue; // prefix is not a known table/alias — skip

            ADTableMeta tableMeta = schemaCache.getTableMetadata(resolvedTable);
            if (tableMeta == null) continue; // already caught above

            if (!tableMeta.hasColumn(column)) {
                StringBuilder msg = new StringBuilder();
                msg.append("Column '").append(column).append("' does not exist in table '")
                   .append(resolvedTable).append("'");
                ADTableMeta visible = visibleTable(resolvedTable);
                List<String> colSuggestions = visible != null ? visible.findSimilarColumns(column) : List.of();
                if (!colSuggestions.isEmpty()) {
                    msg.append(". Did you mean: ").append(colSuggestions);
                }
                // Include available columns so the LLM can self-correct without an extra getTableMetadata call
                msg.append(". Available columns in ").append(resolvedTable).append(": ")
                   .append(visible != null ? getColumnSummary(visible, this::visibleTable) : "[]");
                log.warning("[SCHEMA-VALIDATE] REJECTED unknown column: " + msg);
                return msg.toString();
            }
        }

        return null; // All tables and columns valid
    }

    /**
     * Builds schema hints for tables referenced in a SQL query.
     * Injected into successful query results so the LLM has column context
     * for follow-up queries without an extra getTableMetadata call.
     * Mirrors QueryToolLogic.generateSchemaHints() from idempiere-hub.
     */
    private JSONObject generateSchemaHints(String sql) {
        if (sql == null) {
            return null; // readTable: the error already lists the table's columns
        }
        ADSchemaCache schemaCache = ADSchemaCache.get();
        Set<String> tableNames = new LinkedHashSet<String>();
        Matcher matcher = TABLE_NAME_PATTERN.matcher(sql);
        while (matcher.find()) {
            tableNames.add(matcher.group(1));
        }
        if (tableNames.isEmpty()) return null;

        JSONArray tablesArray = new JSONArray();
        for (String tableName : tableNames) {
            ADTableMeta meta = visibleTable(tableName);
            if (meta == null) continue;

            JSONObject tableInfo = new JSONObject();
            tableInfo.put("tableName", meta.getTableName());

            // Key + FK columns first (most useful for JOIN construction)
            JSONArray keyAndFk = new JSONArray();
            JSONArray other = new JSONArray();
            for (ADColumnMeta col : meta.getColumns()) {
                if (col.isKey() || col.getForeignTable() != null) {
                    keyAndFk.put(col.isKey() ? col.getColumnName()
                        : foreignKeyLabel(col, this::visibleTable));
                } else {
                    other.put(col.getColumnName());
                }
            }
            tableInfo.put("keyAndFkColumns", keyAndFk);
            tableInfo.put("otherColumns", other);
            tablesArray.put(tableInfo);
        }

        if (tablesArray.length() == 0) return null;

        JSONObject hints = new JSONObject();
        hints.put("tables", tablesArray);
        hints.put("hint", "Use exact column names above for follow-up queries.");
        return hints;
    }

    /**
     * Returns a compact column list for the table: column names grouped as
     * key, FKs, and other — enough for the LLM to rewrite a query without
     * a separate getTableMetadata call.
     */
    /**
     * Maps each table name and alias of the FROM/JOIN clauses (upper case) to its table name.
     */
    private static Map<String, String> aliasToTable(String sql) {
        Map<String, String> aliasToTable = new java.util.HashMap<String, String>();
        Matcher aliasMatcher = TABLE_ALIAS_PATTERN.matcher(sql);
        while (aliasMatcher.find()) {
            String tblName = aliasMatcher.group(1);
            String alias = aliasMatcher.group(2);
            // Map both the table name itself and any alias to the table
            aliasToTable.put(tblName.toUpperCase(), tblName);
            if (alias != null && !alias.isEmpty()) {
                aliasToTable.put(alias.toUpperCase(), tblName);
            }
        }
        return aliasToTable;
    }

    /**
     * A foreign key with the table it points to and that table's name columns, so the model can JOIN for names
     * instead of looking records up one by one (CLD-2435), e.g. "C_BPartner_ID -> C_BPartner (name: Name)".
     *
     * @param col foreign key column
     * @param tableLookup table name to AD metadata
     * @return the label; just "column -> table" when the table or its name columns are unknown
     */
    public static String foreignKeyLabel(ADColumnMeta col, Function<String, ADTableMeta> tableLookup) {
        String target = col.getForeignTable();
        if (target == null) {
            return col.getColumnName();
        }
        ADTableMeta targetMeta = tableLookup.apply(target);
        String targetName = targetMeta != null ? targetMeta.getTableName() : target;
        List<String> names = targetMeta != null ? targetMeta.getIdentifierColumns() : java.util.Collections.emptyList();
        return col.getColumnName() + " -> " + targetName + (names.isEmpty() ? "" : " (name: " + String.join(", ", names) + ")");
    }

    /** PostgreSQL "column pp.validfrom does not exist" or "column "validfrom" does not exist" */
    private static final Pattern MISSING_COLUMN_PATTERN = Pattern.compile(
        "column\\s+(?:\"?([A-Za-z_][A-Za-z0-9_]*)\"?\\.)?\"?([A-Za-z_][A-Za-z0-9_]*)\"?\\s+does not exist",
        Pattern.CASE_INSENSITIVE);

    /**
     * Adds the table's columns and close matches to a "column ... does not exist" error from the database, so the
     * model can correct the query (CLD-2427; port of clde-hub QueryToolLogic.enhanceErrorMessage). The table is
     * the one the alias names, or the only table of the query when the column is unqualified. Other errors are
     * returned unchanged.
     *
     * @param errorMessage database error message
     * @param sql the model's SQL
     * @param tableLookup table name to AD metadata, null when unknown
     * @return the message, with the table's columns appended when the table is known
     */
    public static String enrichDatabaseError(String errorMessage, String sql, Function<String, ADTableMeta> tableLookup) {
        if (errorMessage == null || sql == null) {
            return errorMessage;
        }
        Matcher matcher = MISSING_COLUMN_PATTERN.matcher(errorMessage);
        if (!matcher.find()) {
            return errorMessage;
        }
        String alias = matcher.group(1);
        String column = matcher.group(2);

        Map<String, String> aliasToTable = aliasToTable(sql);
        String tableName = null;
        if (alias != null) {
            tableName = aliasToTable.get(alias.toUpperCase());
        } else {
            Set<String> tables = new LinkedHashSet<String>(aliasToTable.values());
            if (tables.size() == 1) {
                tableName = tables.iterator().next();
            }
        }
        ADTableMeta table = tableName != null ? tableLookup.apply(tableName) : null;
        if (table == null) {
            return errorMessage;
        }

        StringBuilder enriched = new StringBuilder(errorMessage);
        enriched.append(". Column '").append(column).append("' does not exist in table '")
                .append(table.getTableName()).append("'");
        List<String> suggestions = table.findSimilarColumns(column);
        if (!suggestions.isEmpty()) {
            enriched.append(". Did you mean: ").append(suggestions);
        }
        enriched.append(". Available columns in ").append(table.getTableName()).append(": ")
                .append(getColumnSummary(table, tableLookup));
        return enriched.toString();
    }

    private static String getColumnSummary(ADTableMeta tableMeta, Function<String, ADTableMeta> tableLookup) {
        List<String> keyAndFk = new ArrayList<String>();
        List<String> other = new ArrayList<String>();
        for (ADColumnMeta col : tableMeta.getColumns()) {
            if (col.isKey() || col.getForeignTable() != null) {
                keyAndFk.add(col.isKey() ? col.getColumnName() : foreignKeyLabel(col, tableLookup));
            } else {
                other.add(col.getColumnName());
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(keyAndFk); // key + FK columns first (most useful for JOINs)
        if (!other.isEmpty()) {
            sb.append(", other: ").append(other);
        }
        return sb.toString();
    }

    /**
     * Validate a single table name against the AD schema cache.
     *
     * @param tableName table name to validate
     * @return error message if invalid, null if valid
     */
    private String validateTableName(String tableName) {
        if (tableName == null || tableName.isEmpty()) {
            return "Table name is required";
        }

        ADSchemaCache schemaCache = ADSchemaCache.get();
        if (!schemaCache.tableExists(tableName)) {
            List<String> suggestions = visibleSuggestions(tableName);
            StringBuilder msg = new StringBuilder();
            msg.append("Table '").append(tableName).append("' does not exist in the Application Dictionary");
            if (!suggestions.isEmpty()) {
                msg.append(". Did you mean: ").append(suggestions);
            }
            return msg.toString();
        }

        return null; // Valid
    }

    private String createErrorResponse(String message) {
        JSONObject error = new JSONObject();
        error.put("error", true);
        error.put("message", message);
        return error.toString();
    }

    /**
     * Error response that includes schema hints for tables mentioned in the failed SQL.
     * Lets the LLM self-correct in the next attempt without a separate getTableMetadata call.
     */
    private String createErrorResponseWithSchema(String message, String sql) {
        JSONObject error = new JSONObject();
        error.put("error", true);
        error.put("message", message);
        JSONObject hints = generateSchemaHints(sql);
        if (hints != null) {
            error.put("schemaHints", hints);
        }
        return error.toString();
    }

    /**
     * Fire tool start callback if callback is configured.
     */
    private void fireToolStart(String toolName, String args) {
        log.log(Level.FINE, "[TOOL] Starting: " + toolName);
        if (callback != null) {
            try {
                callback.onToolStart(toolName, args);
            } catch (Exception e) {
                log.warning("Error in onToolStart callback: " + e.getMessage());
            }
        }
    }

    /**
     * Fire tool complete callback if callback is configured.
     */
    private void fireToolComplete(String toolName, String result) {
        log.log(Level.FINE, "[TOOL] Completed: " + toolName);
        if (callback != null) {
            try {
                callback.onToolComplete(toolName, result);
            } catch (Exception e) {
                log.warning("Error in onToolComplete callback: " + e.getMessage());
            }
        }
    }

    /**
     * Fire tool error callback if callback is configured.
     */
    private void fireToolError(String toolName, String error) {
        log.warning("[TOOL] Error in " + toolName + ": " + error);
        if (callback != null) {
            try {
                callback.onToolError(toolName, error);
            } catch (Exception e) {
                log.warning("Error in onToolError callback: " + e.getMessage());
            }
        }
    }

    /**
     * Truncate string for logging.
     */
    private String truncate(String s, int maxLength) {
        if (s == null) return "";
        if (s.length() <= maxLength) return s;
        return s.substring(0, maxLength) + "...";
    }

    // ========================================================================
    // Role view of the dictionary (CLD-2546)
    // ========================================================================

    /** AI setting that turns the free-SQL tools off (default on, CLD-2546; AD_Dataset ai.settings since CLD-3146) */
    public static final String SETTING_QUERY_DATABASE_ENABLED = "queryDatabaseEnabled";

    private MRole role() {
        if (role == null) {
            role = SecureDatabaseQueryExecutor.callerRights(ctx);
        }
        return role;
    }

    private boolean canReadTable(ADTableMeta table) {
        return roleView(table) != null;
    }

    /**
     * The table as the caller's role sees it: null when the role may not read the table, else without the columns
     * the role's column access hides. The model learns nothing about what it may not read.
     */
    private ADTableMeta roleView(ADTableMeta table) {
        return roleViews.computeIfAbsent(table.getAdTableId(), id -> {
            if (!role().isTableAccess(id, true)) {
                return Optional.empty();
            }
            List<String> hidden = ColumnAccessGuard.hiddenColumns(role(), id);
            if (hidden.isEmpty()) {
                return Optional.of(table);
            }
            List<ADColumnMeta> visible = new ArrayList<>();
            for (ADColumnMeta col : table.getColumns()) {
                if (hidden.stream().noneMatch(h -> h.equalsIgnoreCase(col.getColumnName()))) {
                    visible.add(col);
                }
            }
            return Optional.of(new ADTableMeta(table.getAdTableId(), table.getTableName(), table.getName(),
                table.getDescription(), table.getAccessLevel(), table.isView(), visible));
        }).orElse(null);
    }

    /** Metadata of a table the caller's role may read, without its hidden columns; null otherwise. */
    ADTableMeta visibleTable(String tableName) {
        ADTableMeta meta = tableName != null ? ADSchemaCache.get().getTableMetadata(tableName) : null;
        return meta != null ? roleView(meta) : null;
    }

    /**
     * The columns the caller's role may read, comma-separated, for a select list instead of {@code *}: {@code *}
     * would include the hidden ones and is refused for such a table. {@code *} when the role may not read the table
     * at all, so the executor refuses and audits it.
     */
    private String visibleColumnList(String tableName) {
        ADTableMeta meta = visibleTable(tableName);
        if (meta == null || meta.getColumns().isEmpty()) {
            return "*";
        }
        List<String> names = new ArrayList<>();
        for (ADColumnMeta col : meta.getColumns()) {
            names.add(col.getColumnName());
        }
        return String.join(", ", names);
    }

    /** The error answer when the tenant switched free SQL off ({@value #SETTING_QUERY_DATABASE_ENABLED} false); else null */
    private String freeSqlSwitchedOff(String toolName) {
        if (AISettings.queryDatabaseEnabled(ctx)) {
            return null;
        }
        String msg = "Free SQL queries are switched off for this role or tenant (AI setting "
            + SETTING_QUERY_DATABASE_ENABLED + "). Read the rows with readTable instead; for sums, counts or grouping tell the user an administrator can"
            + " switch free SQL on.";
        fireToolError(toolName, msg);
        return createErrorResponse(msg);
    }

    /** Table name suggestions, only tables the caller's role may read. */
    private List<String> visibleSuggestions(String tableName) {
        List<String> visible = new ArrayList<>();
        for (String suggestion : ADSchemaCache.get().suggestTable(tableName)) {
            if (visibleTable(suggestion) != null) {
                visible.add(suggestion);
            }
        }
        return visible;
    }
}
