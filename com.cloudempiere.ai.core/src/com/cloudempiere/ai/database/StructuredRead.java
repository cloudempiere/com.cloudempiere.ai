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
package com.cloudempiere.ai.database;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.compiere.util.DisplayType;

import dev.langchain4j.model.output.structured.Description;

import com.cloudempiere.ai.database.dto.ADColumnMeta;
import com.cloudempiere.ai.database.dto.ADTableMeta;

/**
 * The query of the structured data tool (CLD-3143, ADR-068): one table, columns from the dictionary, filters as
 * column, operator and value, and values only as bind parameters. It builds the WHERE clause itself from the
 * dictionary's column names, so the model's text never becomes SQL; iDempiere's {@code Query} then adds the role's
 * access filter.
 *
 * <p>Checks here need no database: the caller passes the table's metadata, the columns the role may not read and
 * the sensitive columns. A model mistake (unknown column, bad operator or value) is an {@link IllegalArgumentException}
 * the model can correct; a column the role may not read, or a sensitive one in a filter or the order, is a
 * {@link SecurityException}, audited as a refusal.
 */
public final class StructuredRead {

    /** Most values of one {@code in} filter */
    public static final int MAX_IN_VALUES = 200;

    private static final Pattern ORDER_ITEM = Pattern.compile("(?i)^\\s*([A-Za-z_][A-Za-z0-9_]*)(?:\\s+(ASC|DESC))?\\s*$");

    /** One filter of the tool: a column, an operator and its value(s). Public fields: the tool's JSON maps onto them. */
    public static class Filter {
        /** Column name from the dictionary */
        @Description("Column name, e.g. DocStatus")
        public String column;
        /** =, !=, <, <=, >, >=, like, contains, startswith, endswith, in, isNull, isNotNull; OData eq, ne, lt, le, gt, ge */
        @Description("One of =, !=, <, <=, >, >=, contains, startswith, endswith, like, in, isNull, isNotNull "
            + "(OData eq, ne, lt, le, gt, ge also work); text comparisons are case-insensitive")
        public String operator;
        /** The value; for {@code like} with % and _ as wildcards; for {@code in} a comma-separated list */
        @Description("The value: a number, a date as yyyy-MM-dd, Y or N, or text; for like with % as wildcard "
            + "(case-insensitive); for in a comma-separated list. Leave empty for isNull and isNotNull")
        public String value;
        /** The values of an {@code in} filter, instead of a comma-separated value */
        @Description("Values of an in filter, instead of a comma-separated value")
        public List<String> values;

        public Filter() {
        }

        public Filter(String column, String operator, String value) {
            this.column = column;
            this.operator = operator;
            this.value = value;
        }

        @Override
        public String toString() {
            return column + " " + operator + " " + (values != null ? values : value);
        }
    }

    private final String tableName;
    private final List<String> selectColumns;
    private final String whereClause;
    private final List<Object> parameters;
    private final String orderBy;
    private final int maxRows;
    private final List<String> redacted;

    private StructuredRead(String tableName, List<String> selectColumns, String whereClause, List<Object> parameters,
            String orderBy, int maxRows, List<String> redacted) {
        this.tableName = tableName;
        this.selectColumns = selectColumns;
        this.whereClause = whereClause;
        this.parameters = parameters;
        this.orderBy = orderBy;
        this.maxRows = maxRows;
        this.redacted = redacted;
    }

    /**
     * Checks the request against the dictionary and builds the query.
     *
     * @param table     the table's metadata with every column (not the role's view)
     * @param hidden    columns the role may not read
     * @param sensitive sensitive columns: may be selected (the value is redacted), not filtered or ordered by
     * @param columns   columns to return; empty or null = every column the role may read
     * @param filters   filters, all of them must hold; may be null
     * @param order     {@code Column} or {@code Column DESC} items; may be null
     * @param maxRows   rows to return; null or below 1 = {@code defaultRows}, at most {@code rowCap}
     * @param defaultRows rows when the model gives none (AI setting readTableDefaultRows)
     * @param rowCap    most rows of one call (AI setting readTableMaxRows)
     * @return the query
     * @throws IllegalArgumentException for a request the model can correct
     * @throws SecurityException        for a column the role may not read
     */
    public static StructuredRead plan(ADTableMeta table, Collection<String> hidden, Collection<String> sensitive,
            List<String> columns, List<Filter> filters, List<String> order, Integer maxRows, int defaultRows,
            int rowCap) {
        Set<String> hiddenUpper = upper(hidden);
        Set<String> sensitiveUpper = upper(sensitive);

        // select list: the key first, so the rows can be told apart and names looked up later
        LinkedHashSet<String> select = new LinkedHashSet<>();
        for (ADColumnMeta col : table.getColumns()) {
            if (col.isKey()) {
                select.add(col.getColumnName());
            }
        }
        if (columns == null || columns.isEmpty()) {
            for (ADColumnMeta col : table.getColumns()) {
                if (!hiddenUpper.contains(upper(col.getColumnName())) && readable(col)) {
                    select.add(col.getColumnName());
                }
            }
        } else {
            for (String name : columns) {
                ADColumnMeta col = column(table, name, hiddenUpper, "select");
                if (!readable(col)) {
                    throw new IllegalArgumentException("Column " + col.getColumnName() + " holds binary data and cannot be read");
                }
                select.add(col.getColumnName());
            }
        }
        select.removeIf(c -> hiddenUpper.contains(upper(c))); // a key the role may not read is not returned either

        StringBuilder where = new StringBuilder();
        List<Object> params = new ArrayList<>();
        if (filters != null) {
            for (Filter filter : filters) {
                if (filter == null) {
                    continue;
                }
                ADColumnMeta col = column(table, filter.column, hiddenUpper, "filter");
                if (sensitiveUpper.contains(upper(col.getColumnName()))) {
                    // a filter would probe the value: a refusal, logged like free SQL's (ADR-067)
                    throw new SecurityException("Column " + col.getColumnName()
                        + " is sensitive: it can be selected (its value is redacted), not used in a filter");
                }
                if (where.length() > 0) {
                    where.append(" AND ");
                }
                where.append(condition(col, filter, params));
            }
        }

        List<String> orderItems = new ArrayList<>();
        if (order != null) {
            for (String item : order) {
                if (item == null || item.isBlank()) {
                    continue;
                }
                Matcher m = ORDER_ITEM.matcher(item);
                if (!m.matches()) {
                    throw new IllegalArgumentException("Order item '" + item + "' must be a column name, optionally"
                        + " followed by ASC or DESC");
                }
                ADColumnMeta col = column(table, m.group(1), hiddenUpper, "order by");
                if (sensitiveUpper.contains(upper(col.getColumnName()))) {
                    throw new SecurityException("Column " + col.getColumnName()
                        + " is sensitive: it can be selected (its value is redacted), not used to order");
                }
                orderItems.add(col.getColumnName() + (m.group(2) != null ? " " + m.group(2).toUpperCase(Locale.ROOT) : ""));
            }
        }

        List<String> redacted = new ArrayList<>();
        for (String c : select) {
            if (sensitiveUpper.contains(upper(c))) {
                redacted.add(c);
            }
        }
        int rows = rowLimit(maxRows, defaultRows, rowCap);
        return new StructuredRead(table.getTableName(), new ArrayList<>(select), where.toString(), params,
            String.join(", ", orderItems), rows, redacted);
    }

    /**
     * @return the rows one call returns: {@code maxRows} up to {@code rowCap}, {@code defaultRows} when not given
     */
    public static int rowLimit(Integer maxRows, int defaultRows, int rowCap) {
        return maxRows == null || maxRows < 1 ? Math.min(defaultRows, rowCap) : Math.min(maxRows, rowCap);
    }

    private static ADColumnMeta column(ADTableMeta table, String name, Set<String> hiddenUpper, String use) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("A column name is missing (" + use + ")");
        }
        ADColumnMeta col = table.getColumn(name.trim());
        if (col == null) {
            List<String> similar = new ArrayList<>(table.findSimilarColumns(name.trim()));
            similar.removeIf(c -> hiddenUpper.contains(upper(c)));
            if (!similar.isEmpty()) {
                throw new IllegalArgumentException("Column " + name + " does not exist in " + table.getTableName()
                    + "; did you mean " + String.join(", ", similar) + "?");
            }
            List<String> readable = new ArrayList<>();
            for (ADColumnMeta c : table.getColumns()) {
                if (!hiddenUpper.contains(upper(c.getColumnName()))) {
                    readable.add(c.getColumnName());
                }
            }
            throw new IllegalArgumentException("Column " + name + " does not exist in " + table.getTableName()
                + "; its columns: " + String.join(", ", readable));
        }
        if (hiddenUpper.contains(upper(col.getColumnName()))) {
            throw new SecurityException("The role may not read column " + col.getColumnName() + " of "
                + table.getTableName() + " (" + use + ")");
        }
        return col;
    }

    private static String condition(ADColumnMeta col, Filter filter, List<Object> params) {
        String name = col.getColumnName();
        String op = filter.operator == null ? "=" : filter.operator.trim();
        switch (op.toLowerCase(Locale.ROOT)) {
            case "=": case "eq":
                return binary(col, "=", filter, params);
            case "!=": case "<>": case "ne":
                return binary(col, "<>", filter, params);
            case "<": case "lt":
                return binary(col, "<", filter, params);
            case "<=": case "le":
                return binary(col, "<=", filter, params);
            case ">": case "gt":
                return binary(col, ">", filter, params);
            case ">=": case "ge":
                return binary(col, ">=", filter, params);
            case "like": case "ilike": case "contains": case "startswith": case "endswith": {
                if (kind(col) != Kind.TEXT) {
                    throw new IllegalArgumentException(op + " works on text columns only; " + name + " is not one");
                }
                String value = required(col, filter.value);
                String lower = op.toLowerCase(Locale.ROOT);
                // contains / startswith / endswith as in OData: the value is matched as written (% and _ escaped)
                if (!lower.endsWith("like")) {
                    String literal = value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
                    value = (lower.equals("startswith") ? "" : "%") + literal + (lower.equals("endswith") ? "" : "%");
                }
                params.add(value);
                // the escape character stated, so PostgreSQL and Oracle read \% and \_ alike
                return "UPPER(" + name + ") LIKE UPPER(?)" + (lower.endsWith("like") ? "" : " ESCAPE '\\'");
            }
            case "in": {
                List<String> values = filter.values != null && !filter.values.isEmpty() ? filter.values
                    : filter.value != null ? List.of(filter.value.split(",")) : Collections.emptyList();
                if (values.isEmpty()) {
                    throw new IllegalArgumentException("in on " + name + " needs at least one value");
                }
                if (values.size() > MAX_IN_VALUES) {
                    throw new IllegalArgumentException("in on " + name + " takes at most " + MAX_IN_VALUES + " values");
                }
                StringBuilder sb = new StringBuilder(name).append(" IN (");
                for (int i = 0; i < values.size(); i++) {
                    sb.append(i == 0 ? "?" : ",?");
                    params.add(convert(col, values.get(i).trim()));
                }
                return sb.append(')').toString();
            }
            case "isnull": case "is null":
                return name + " IS NULL";
            case "isnotnull": case "is not null": case "notnull":
                return name + " IS NOT NULL";
            default:
                throw new IllegalArgumentException("Unknown operator '" + filter.operator
                    + "'; use =, !=, <, <=, >, >=, like, contains, startswith, endswith, in, isNull or isNotNull"
                    + " (OData eq, ne, lt, le, gt, ge also work)");
        }
    }

    private static String binary(ADColumnMeta col, String sqlOp, Filter filter, List<Object> params) {
        params.add(convert(col, required(col, filter.value)));
        return col.getColumnName() + " " + sqlOp + " ?";
    }

    private static String required(ADColumnMeta col, String value) {
        if (value == null) {
            throw new IllegalArgumentException("The filter on " + col.getColumnName() + " needs a value"
                + " (use isNull for empty values)");
        }
        return value;
    }

    enum Kind { ID, INTEGER, NUMBER, DATE, YESNO, TEXT, BINARY }

    static Kind kind(ADColumnMeta col) {
        if (col.isKey()) {
            return Kind.ID;
        }
        switch (col.getAdReferenceId()) {
            case DisplayType.Table: case DisplayType.Search:
                // a Table or Search reference can be keyed on text, e.g. AD_Language: an ID only for *_ID columns
                return col.getColumnName().toUpperCase(Locale.ROOT).endsWith("_ID") ? Kind.ID : Kind.TEXT;
            case DisplayType.ID: case DisplayType.TableDir:
            case DisplayType.Location: case DisplayType.Locator: case DisplayType.Account:
            case DisplayType.PAttribute: case DisplayType.Assignment: case DisplayType.Image:
                return Kind.ID;
            case DisplayType.Integer:
                return Kind.INTEGER;
            case DisplayType.Amount: case DisplayType.Number: case DisplayType.CostPrice: case DisplayType.Quantity:
                return Kind.NUMBER;
            case DisplayType.Date: case DisplayType.DateTime: case DisplayType.Time:
                return Kind.DATE;
            case DisplayType.YesNo:
                return Kind.YESNO;
            case DisplayType.Binary:
                return Kind.BINARY;
            default:
                return Kind.TEXT;
        }
    }

    private static boolean readable(ADColumnMeta col) {
        return kind(col) != Kind.BINARY;
    }

    /**
     * The value as the bind parameter the column's type needs.
     *
     * @throws IllegalArgumentException when the text is not a value of that type
     */
    static Object convert(ADColumnMeta col, String value) {
        String v = value.trim();
        try {
            switch (kind(col)) {
                case ID:
                case INTEGER:
                    return Integer.valueOf(v);
                case NUMBER:
                    return new BigDecimal(v);
                case DATE:
                    return timestamp(v);
                case YESNO:
                    return yesNo(v);
                case BINARY:
                    throw new IllegalArgumentException("Column " + col.getColumnName() + " holds binary data");
                default:
                    return value; // text as given: it is a bind parameter, never part of the SQL
            }
        } catch (NumberFormatException | DateTimeParseException e) {
            throw new IllegalArgumentException("'" + value + "' is not a valid value for " + col.getColumnName()
                + " (" + kind(col).name().toLowerCase(Locale.ROOT) + ")");
        }
    }

    private static Timestamp timestamp(String v) {
        if (v.length() == 10) {
            return Timestamp.valueOf(LocalDate.parse(v).atStartOfDay());
        }
        return Timestamp.valueOf(LocalDateTime.parse(v.replace(' ', 'T')));
    }

    private static String yesNo(String v) {
        switch (v.toUpperCase(Locale.ROOT)) {
            case "Y": case "YES": case "TRUE":
                return "Y";
            case "N": case "NO": case "FALSE":
                return "N";
            default:
                throw new IllegalArgumentException("'" + v + "' is not Y or N");
        }
    }

    private static Set<String> upper(Collection<String> names) {
        Set<String> set = new java.util.HashSet<>();
        if (names != null) {
            for (String n : names) {
                set.add(upper(n));
            }
        }
        return set;
    }

    private static String upper(String name) {
        return name.toUpperCase(Locale.ROOT);
    }

    public String getTableName() {
        return tableName;
    }

    /** Columns to read, the key first */
    public List<String> getSelectColumns() {
        return selectColumns;
    }

    /** WHERE clause with ? for every value; empty for no filter */
    public String getWhereClause() {
        return whereClause;
    }

    /** The bind parameters, in the order of the ? */
    public List<Object> getParameters() {
        return parameters;
    }

    /** ORDER BY clause, empty for none */
    public String getOrderBy() {
        return orderBy;
    }

    public int getMaxRows() {
        return maxRows;
    }

    /** Selected sensitive columns: their values are replaced */
    public List<String> getRedacted() {
        return redacted;
    }

    /** The request as text for the audit log: the SQL parts and the values */
    public String describe() {
        return "SELECT " + String.join(", ", selectColumns) + " FROM " + tableName
            + (whereClause.isEmpty() ? "" : " WHERE " + whereClause)
            + (orderBy.isEmpty() ? "" : " ORDER BY " + orderBy)
            + " LIMIT " + maxRows + (parameters.isEmpty() ? "" : " -- values " + parameters);
    }
}
