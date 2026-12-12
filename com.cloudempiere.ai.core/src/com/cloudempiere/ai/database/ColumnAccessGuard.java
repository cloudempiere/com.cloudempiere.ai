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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.compiere.model.MColumn;
import org.compiere.model.MRole;
import org.compiere.model.MTable;
import org.compiere.util.DisplayType;

/**
 * Column rules for the AI's free SQL on one table (CLD-2546). Result labels can be renamed with an alias
 * ({@code SELECT Token AS t}), so the rules look at the SQL, not at the result:
 * <ul>
 * <li><b>Hidden</b> columns (the role's column access excludes them): the query may not name them, and may not use
 * {@code *}, which would include them.</li>
 * <li><b>Sensitive</b> columns (passwords, tokens, keys, by name): the query may name them only as plain select items,
 * whose values are then redacted; in an alias, an expression, WHERE or ORDER BY they would leak or could be probed.</li>
 * <li><b>Whole rows</b>: the table or its alias as a value ({@code row_to_json(bp)}, {@code SELECT bp},
 * {@code (bp).*}) carries every column without naming one, so it is refused; {@code alias.column} is fine.</li>
 * <li>Unicode-escaped identifiers ({@code U&"\0050assword"}) hide a column's name, so they are refused.</li>
 * </ul>
 * String literals are ignored, so {@code WHERE Name = 'Token'} does not count as naming a column.
 */
public final class ColumnAccessGuard {

    /** Column name parts that mark a sensitive column; its values are redacted. */
    static final String[] SENSITIVE_PATTERNS = {
        "PASSWORD", "USERPIN", "CREDITCARD", "CVV", "CVC", "SSN",
        "TAXID", "BANKACCOUNT", "IBAN", "APIKEY", "TOKEN", "SECRET",
        "SALT", "LDAP", "PRIVATEKEY", "CERTIFICATE"
    };


    /**
     * {@code *} or {@code t.*} as a plain select item: after {@code SELECT [ALL|DISTINCT]} or a comma, before a comma or
     * {@code FROM}; not {@code COUNT(*)}
     */
    private static final Pattern STAR = Pattern.compile(
        "(?i)(?:\\bSELECT\\s+(?:(?:DISTINCT|ALL)\\s+)?|,\\s*)(?:[\\w$\"]+\\.)?\\*(?=\\s*(?:,|\\bFROM\\b))");

    /** {@code .*} anywhere: a whole row ({@code to_jsonb(t.*)}, {@code ROW(t.*)}, {@code (t).*}) unless a plain select item */
    private static final Pattern DOT_STAR = Pattern.compile("\\.\\s*\\*");

    /** An ORDER BY or GROUP BY clause, up to what may follow it */
    private static final Pattern ORDER_OR_GROUP_BY = Pattern.compile(
        "(?is)\\b(?:ORDER|GROUP)\\s+BY\\b(.*?)(?=\\b(?:HAVING|ORDER|LIMIT|OFFSET|FETCH|FOR)\\b|$)");

    /** An ordinal item in such a clause: {@code 2}, {@code , 3 DESC} */
    private static final Pattern ORDINAL = Pattern.compile("(?:^|,)\\s*\\d+\\b");

    /** Unicode-escaped identifier or string: {@code U&"..."} or {@code U&'...'} */
    private static final Pattern UNICODE_ESCAPE = Pattern.compile("(?i)\\bU&[\"']");

    private ColumnAccessGuard() {
    }

    /** True when the column name contains a sensitive part ({@link #SENSITIVE_PATTERNS}). */
    public static boolean isSensitive(String columnName) {
        String upper = columnName.toUpperCase(Locale.ROOT);
        for (String pattern : SENSITIVE_PATTERNS) {
            if (upper.contains(pattern)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Why the query breaks a column rule, or null when it does not.
     *
     * @param sql       the query (one table)
     * @param hidden    columns of the table the role may not read
     * @param sensitive sensitive columns of the table
     * @return the reason, or null
     */
    public static String check(String sql, Collection<String> hidden, Collection<String> sensitive) {
        return check(sql, null, null, hidden, sensitive);
    }

    /**
     * Why the query breaks a column rule, or null when it does not.
     *
     * @param sql       the query (one table)
     * @param tableName the table, for the whole-row check; null to skip it
     * @param alias     the table's alias in the query, or null
     * @param hidden    columns of the table the role may not read
     * @param sensitive sensitive columns of the table
     * @return the reason, or null
     */
    public static String check(String sql, String tableName, String alias, Collection<String> hidden,
            Collection<String> sensitive) {
        if (UNICODE_ESCAPE.matcher(sql).find()) {
            return "Unicode-escaped identifiers (U&\"...\") are not allowed";
        }
        // dollar quoting and backslash escapes change where a literal ends; ReadOnlySqlValidator refuses them too
        if (sql.indexOf('$') >= 0 || sql.indexOf('\\') >= 0) {
            return "Dollar quoting and backslashes are not allowed";
        }
        String text = blankLiterals(sql);
        String rowError = wholeRow(text, tableName, alias);
        if (rowError != null) {
            return rowError;
        }
        if (DOT_STAR.matcher(STAR.matcher(text).replaceAll(" ")).find()) {
            return "A whole row (t.* other than as a select item) cannot be used: it would include every column";
        }
        for (String column : hidden) {
            if (names(text, column)) {
                return "The role may not read column " + column;
            }
        }
        if (!hidden.isEmpty() && STAR.matcher(text).find()) {
            return "The role may not read every column of this table (" + String.join(", ", hidden)
                + "): list the columns instead of *";
        }
        for (String column : sensitive) {
            String quoted = Pattern.quote(column);
            // plain select items: after SELECT [DISTINCT] or a comma, optionally qualified, before a comma or FROM
            String rest = text.replaceAll("(?i)(\\bSELECT\\s+(?:DISTINCT\\s+)?|,)\\s*(?:[\\w$\"]+\\.)?\"?" + quoted
                + "\"?\\s*(?=,|\\bFROM\\b)", "$1 ");
            if (names(rest, column)) {
                return "Column " + column + " is sensitive: it can only be selected as it is (its values are"
                    + " redacted), not used in an alias, an expression, WHERE or ORDER BY";
            }
            if (names(text, column) && ordinalOrderOrGroup(text)) {
                return "Column " + column + " is sensitive: order or group by column names, not positions";
            }
        }
        return null;
    }

    /**
     * Columns of the table the role may not read: excluded by the role's column access. Button columns are left out:
     * core refuses them when the role cannot run their process, which says nothing about reading the value.
     */
    public static List<String> hiddenColumns(MRole role, int tableId) {
        List<String> hidden = new ArrayList<>();
        MTable table = MTable.get(tableId);
        if (table == null) {
            return hidden;
        }
        for (MColumn column : table.getColumns(false)) {
            if (column.getAD_Reference_ID() == DisplayType.Button && !canRunButton(role, column)) {
                continue; // core refuses it for the process or info window, not for reading the value
            }
            if (!role.isColumnAccess(tableId, column.getAD_Column_ID(), true)) {
                hidden.add(column.getColumnName());
            }
        }
        return hidden;
    }

    /**
     * Whether the role may run the button's process or info window: only then does {@code MRole.isColumnAccess} get
     * to the role's column exclusions for a Button column, which must hide it as any other column.
     */
    private static boolean canRunButton(MRole role, MColumn column) {
        if (column.getAD_Process_ID() > 0) {
            return role.getProcessAccess(column.getAD_Process_ID()) != null;
        }
        if (column.getAD_InfoWindow_ID() > 0) {
            return role.getInfoAccess(column.getAD_InfoWindow_ID()) != null;
        }
        return true;
    }

    /** Sensitive columns of the table ({@link #isSensitive(String)}). */
    public static List<String> sensitiveColumns(int tableId) {
        List<String> sensitive = new ArrayList<>();
        MTable table = MTable.get(tableId);
        if (table != null) {
            for (MColumn column : table.getColumns(false)) {
                if (isSensitive(column.getColumnName())) {
                    sensitive.add(column.getColumnName());
                }
            }
        }
        return sensitive;
    }

    /**
     * The SQL with each string literal's text removed ({@code 'abc'} becomes {@code ''}) and quoted identifiers kept,
     * scanned left to right so an apostrophe inside {@code "a'"} does not open a literal that hides the next column.
     * An unterminated quote blanks the rest; such SQL is invalid. Dollar quoting and backslash escapes are refused
     * before this runs, as they would move the end of a literal.
     */
    static String blankLiterals(String sql) {
        StringBuilder out = new StringBuilder(sql.length());
        int i = 0;
        int n = sql.length();
        while (i < n) {
            char c = sql.charAt(i);
            if (c == '\'' || c == '"') {
                int j = i + 1;
                while (j < n) {
                    if (sql.charAt(j) == c) {
                        if (j + 1 < n && sql.charAt(j + 1) == c) { // doubled quote inside
                            j += 2;
                            continue;
                        }
                        break;
                    }
                    j++;
                }
                if (c == '"') {
                    out.append(sql, i, Math.min(j + 1, n)); // identifier: keep it
                } else {
                    out.append("''");
                }
                i = j + 1;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    /**
     * The table or its alias used as a value, outside its declaration in FROM and outside {@code name.column}.
     */
    private static String wholeRow(String text, String tableName, String alias) {
        if (tableName == null) {
            return null;
        }
        String quotedTable = "\"?" + Pattern.quote(tableName) + "\"?";
        String declaration = "(?i)\\bFROM\\s+" + quotedTable
            + (alias != null && !alias.equalsIgnoreCase(tableName)
                ? "(?:\\s+(?:AS\\s+)?\"?" + Pattern.quote(alias) + "\"?)?" : "")
            + "(?![\\w$\"])";
        String rest = text.replaceFirst(declaration, "FROM ");
        for (String name : new String[] { tableName, alias }) {
            if (name == null) {
                continue;
            }
            Pattern asValue = Pattern.compile("(?i)(?<![\\w$.\"])\"?" + Pattern.quote(name)
                + "\"?(?![\\w$\"])(?!\\s*\\.)");
            if (asValue.matcher(rest).find()) {
                return "The whole row of " + name + " cannot be used (it would include every column):"
                    + " select the columns as " + name + ".<column>";
            }
        }
        return null;
    }

    /** ORDER BY or GROUP BY with a column position, which can sort by a sensitive column without naming it */
    private static boolean ordinalOrderOrGroup(String text) {
        Matcher m = ORDER_OR_GROUP_BY.matcher(text);
        while (m.find()) {
            if (ORDINAL.matcher(m.group(1).trim()).find()) {
                return true;
            }
        }
        return false;
    }

    private static boolean names(String text, String column) {
        return Pattern.compile("(?i)(?<![\\w$])" + Pattern.quote(column) + "(?![\\w$])").matcher(text).find();
    }
}
