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
package com.cloudempiere.ai.rag.ingest;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.logging.Level;
import java.util.regex.Pattern;

import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.Language;
import org.json.JSONObject;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import com.cloudempiere.ai.rag.RagAccess;
import com.cloudempiere.ai.rag.embedding.AIGEmbeddingStore;
import com.cloudempiere.ai.rag.embedding.IEmbeddingStoreProvider;
import com.cloudempiere.ai.rag.embedding.UsageCountingEmbeddingModel;
import com.cloudempiere.ai.rag.ingest.DictionarySources.Source;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;

/**
 * Ingests Application Dictionary objects for semantic search (ADR-072). Which kinds it embeds is a list
 * ({@link DictionarySources}: windows, processes, reports, forms, info windows, workflows and tables by default); the
 * text of an object is built the same way for every kind, from its table's identifier and translated columns plus
 * Description and Help, in every system language ({@code _Trl}).
 *
 * <p>Each row carries its access rule ({@code rag_access}, {@link RagAccess.Rule}): the search shows an object only to
 * a role that may open it. A language whose text equals the base language's gets no row of its own: the search falls
 * back to the other languages (ADR-071). A text that did not change since the last run is not embedded again.
 *
 * <p>Run as System it embeds the shared dictionary, which every tenant finds; run in a tenant it embeds that tenant's
 * own objects. A clean run deletes the rows of objects that are gone, and of kinds no longer listed (CLD-3136).
 *
 * @author Cloudempiere AI Team
 * @version ADR-012, ADR-072
 * @since v0.11.0
 */
@Component(
    service = IKnowledgeIngestor.class,
    immediate = true,
    property = {
        "service.ranking:Integer=100"
    }
)
public class ADMetadataIngestor implements IKnowledgeIngestor {

    private static final CLogger log = CLogger.getCLogger(ADMetadataIngestor.class);

    private static final String SOURCE_TYPE = RagAccess.DICTIONARY_SOURCE_TYPE;

    /** Dictionary names are concatenated into SQL: only plain identifiers */
    private static final Pattern NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_]*$");

    /** String, Text, Text Long */
    private static final String TEXT_REFERENCES = "10,14,36";

    @Reference
    private IEmbeddingStoreProvider storeProvider;

    /** Rows embedded in one call of the embedding model */
    static final int BATCH = 32;

    /** A text column of a dictionary table. */
    public record TextColumn(String name, boolean translated) {
    }

    /**
     * A line some kinds add after the text columns: a label and fixed SQL on alias {@code o}; {@code trlSql}, when
     * set, reads it in a language ({@code ?}) and falls back to {@code sql}, unless {@code trlComplete}: then
     * {@code trlSql} is the whole value outside the base language, fallback included. A {@code trlSql} that reads
     * {@code trl} (the object's {@code _Trl} row) is used only where the SELECT joins it.
     */
    public record Detail(String label, String sql, String trlSql, boolean trlComplete) {
        public Detail(String label, String sql) {
            this(label, sql, null, false);
        }

        public Detail(String label, String sql, String trlSql) {
            this(label, sql, trlSql, false);
        }
    }

    /** The SELECT of one kind in one language; its first {@code languageParams} parameters are the language. */
    public record Select(String sql, int languageParams) {
    }

    /** Columns using a list shown with a list value; DocStatus alone is used by a hundred tables */
    static final int USED_BY = 5;

    /**
     * A field's description or help when the field has none: the column's, translated when the language has it. On
     * {@code trl}, the field's {@code _Trl} row, which every non-base SELECT of a field joins.
     */
    private static Detail columnText(String column) {
        String base = "(SELECT c." + column + " FROM AD_Column c WHERE c.AD_Column_ID = o.AD_Column_ID)";
        return new Detail(column,
            "CASE WHEN COALESCE(o." + column + ", '') = '' THEN " + base + " END",
            "CASE WHEN COALESCE(trl." + column + ", o." + column + ", '') = '' THEN COALESCE((SELECT ct." + column
                + " FROM AD_Column_Trl ct WHERE ct.AD_Column_ID = o.AD_Column_ID AND ct.AD_Language = ?), " + base
                + ") END", true);
    }

    private static String referenceName(String idColumn) {
        return "(SELECT r.Name FROM AD_Reference r WHERE r.AD_Reference_ID = o." + idColumn + ")";
    }

    private static String referenceNameTrl(String idColumn) {
        return "(SELECT rt.Name FROM AD_Reference_Trl rt WHERE rt.AD_Reference_ID = o." + idColumn
            + " AND rt.AD_Language = ?)";
    }

    @Override
    public String getSourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public String getDisplayName() {
        return "Application Dictionary Metadata";
    }

    @Override
    public int getPriority() {
        return 10;  // High priority - fundamental knowledge
    }

    @Override
    public IngestResult ingest(Properties ctx, boolean forceRefresh) {
        IngestResult result = new IngestResult();
        long startTime = System.currentTimeMillis();

        UsageCountingEmbeddingModel embeddingModel = null;
        try {
            if (!storeProvider.isAvailable()) {
                return IngestResult.failed("Embedding store not available: " + storeProvider.getUnavailableReason());
            }

            embeddingModel = UsageCountingEmbeddingModel.forRag(ctx);
            if (embeddingModel == null) {
                return IngestResult.failed("Embedding model not available");
            }

            EmbeddingStore<TextSegment> store = storeProvider.getStore();
            int clientId = Env.getAD_Client_ID(ctx);
            List<Source> sources = DictionarySources.read(ctx);
            List<String> languages = languages();
            log.warning("Dictionary ingestion, client " + clientId + ": " + sources.size() + " kinds, languages "
                + languages + (forceRefresh ? ", every text embedded again" : ""));

            // Every run embeds the objects of the running tenant again: System (0) for the shared dictionary, which
            // every tenant searches, a tenant for its own objects; no copy per tenant. Rows are replaced in place (one
            // row per object and language), so searches during the run keep finding them.
            Timestamp runStart = DB.getSQLValueTSEx(null, "SELECT clock_timestamp()");
            for (Source source : sources) {
                ingestSource(ctx, source, languages, store, embeddingModel, forceRefresh, result);
            }

            // Rows this run did not write: objects removed since the last run, kinds no longer listed, languages no
            // longer used, rows of a login language (before ADR-072). Only after a clean run, so a failed run
            // (provider down, rate limit) keeps the previous index.
            if (result.getErrors().isEmpty()) {
                int deleted = DB.executeUpdateEx("DELETE FROM " + storeProvider.getTableName()
                    + " WHERE SourceType = ? AND AD_Client_ID = ? AND Updated < ?",
                    new Object[] { SOURCE_TYPE, clientId, runStart }, null);
                result.setDocumentsDeleted(deleted);
                log.warning("Dictionary ingestion, client " + clientId + ": " + deleted + " rows removed");
            }

            result.setSuccess(true);

        } catch (Exception e) {
            log.log(Level.SEVERE, "AD metadata ingestion failed", e);
            result.setErrorMessage(e.getMessage());
        }

        if (embeddingModel != null) {
            embeddingModel.record(ctx, "rag-ingest:" + SOURCE_TYPE);
        }
        result.setDurationMs(System.currentTimeMillis() - startTime);
        return result;
    }

    /** @return the base language first, then the active system languages */
    public static List<String> languages() {
        List<String> languages = new ArrayList<>();
        String base = Language.getBaseAD_Language();
        languages.add(base);
        List<List<Object>> rows = DB.getSQLArrayObjectsEx(null, "SELECT AD_Language FROM AD_Language"
            + " WHERE IsActive='Y' AND IsSystemLanguage='Y' ORDER BY AD_Language");
        for (List<Object> row : rows == null ? List.<List<Object>>of() : rows) {
            String language = (String) row.get(0);
            if (!languages.contains(language)) {
                languages.add(language);
            }
        }
        return languages;
    }

    /**
     * @return the text columns of a dictionary table: identifiers first, then translated columns, Description and
     *         Help; translated only when its {@code _Trl} table has the column
     */
    public static List<TextColumn> textColumns(String tableName) {
        List<TextColumn> columns = new ArrayList<>();
        String sql = "SELECT c.ColumnName, CASE WHEN c.IsTranslated = 'Y' AND EXISTS (SELECT 1 FROM AD_Column tc"
            + " JOIN AD_Table tt ON tt.AD_Table_ID = tc.AD_Table_ID WHERE UPPER(tt.TableName) = UPPER(t.TableName || '_Trl')"
            + " AND UPPER(tc.ColumnName) = UPPER(c.ColumnName) AND tc.IsActive = 'Y') THEN 'Y' ELSE 'N' END"
            + " FROM AD_Column c"
            + " JOIN AD_Table t ON t.AD_Table_ID = c.AD_Table_ID"
            + " WHERE UPPER(t.TableName) = UPPER(?) AND c.IsActive = 'Y' AND (c.ColumnSQL IS NULL OR c.ColumnSQL = '')"
            + " AND c.AD_Reference_ID IN (" + TEXT_REFERENCES + ")"
            + " AND (c.IsIdentifier = 'Y' OR c.IsTranslated = 'Y' OR c.ColumnName IN ('Description', 'Help'))"
            + " ORDER BY CASE WHEN c.IsIdentifier = 'Y' THEN 0 ELSE 1 END, c.SeqNo,"
            + " CASE c.ColumnName WHEN 'Name' THEN 0 WHEN 'Description' THEN 1 WHEN 'Help' THEN 2 ELSE 3 END,"
            + " c.ColumnName";
        PreparedStatement pstmt = null;
        ResultSet rs = null;
        try {
            pstmt = DB.prepareStatement(sql, null);
            pstmt.setString(1, tableName);
            rs = pstmt.executeQuery();
            while (rs.next()) {
                String name = rs.getString(1);
                if (NAME.matcher(name).matches()) {
                    columns.add(new TextColumn(name, "Y".equals(rs.getString(2))));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read the columns of " + tableName + ": " + e.getMessage(), e);
        } finally {
            DB.close(rs, pstmt);
        }
        return columns;
    }

    /** @return the column as the dictionary spells it; null when the table has no such column */
    public static String dictionaryColumn(String tableName, String columnName) {
        String name = DB.getSQLValueStringEx(null, "SELECT c.ColumnName FROM AD_Column c"
            + " JOIN AD_Table t ON t.AD_Table_ID = c.AD_Table_ID"
            + " WHERE UPPER(t.TableName) = UPPER(?) AND UPPER(c.ColumnName) = UPPER(?) AND c.IsActive = 'Y'"
            + " AND (c.ColumnSQL IS NULL OR c.ColumnSQL = '')", tableName, columnName);
        return name != null && NAME.matcher(name).matches() ? name : null;
    }

    private static final String TABLE_OF_FIRST_TAB = "(SELECT tb.TableName FROM AD_Tab tab"
        + " JOIN AD_Table tb ON tb.AD_Table_ID = tab.AD_Table_ID"
        + " WHERE tab.AD_Window_ID = o.AD_Window_ID AND tab.IsActive = 'Y' ORDER BY tab.TabLevel, tab.SeqNo LIMIT 1)";
    private static final String TABLE_OF_OBJECT = "(SELECT tb.TableName FROM AD_Table tb"
        + " WHERE tb.AD_Table_ID = o.AD_Table_ID)";

    /**
     * The lines some kinds add after their text columns: where an object is (the window and tab of a field, the table
     * of a column) and what it allows (a column's type, list and validation). Names of windows, tabs and references in
     * the row's language. Fixed SQL per rule, on alias {@code o}.
     */
    public static List<Detail> details(RagAccess.Rule rule) {
        switch (rule) {
            case WINDOW:
                return List.of(new Detail("Table", TABLE_OF_FIRST_TAB));
            case INFO_WINDOW:
            case WORKFLOW:
                return List.of(new Detail("Table", TABLE_OF_OBJECT));
            case FIELD:
                return List.of(
                    new Detail("Window", "(SELECT w.Name FROM AD_Tab tab JOIN AD_Window w"
                        + " ON w.AD_Window_ID = tab.AD_Window_ID WHERE tab.AD_Tab_ID = o.AD_Tab_ID)",
                        "(SELECT wt.Name FROM AD_Tab tab JOIN AD_Window_Trl wt ON wt.AD_Window_ID = tab.AD_Window_ID"
                        + " AND wt.AD_Language = ? WHERE tab.AD_Tab_ID = o.AD_Tab_ID)"),
                    new Detail("Tab", "(SELECT tab.Name FROM AD_Tab tab WHERE tab.AD_Tab_ID = o.AD_Tab_ID)",
                        "(SELECT tt.Name FROM AD_Tab_Trl tt WHERE tt.AD_Tab_ID = o.AD_Tab_ID AND tt.AD_Language = ?)"),
                    new Detail("Column", "(SELECT tb.TableName || '.' || c.ColumnName FROM AD_Column c"
                        + " JOIN AD_Table tb ON tb.AD_Table_ID = c.AD_Table_ID WHERE c.AD_Column_ID = o.AD_Column_ID)"),
                    // the field's own text first (text columns); the column's only where the field has none
                    columnText("Description"),
                    columnText("Help"));
            case COLUMN:
                return List.of(
                    new Detail("Table", TABLE_OF_OBJECT),
                    new Detail("Type", referenceName("AD_Reference_ID"), referenceNameTrl("AD_Reference_ID")),
                    new Detail("Values", referenceName("AD_Reference_Value_ID"),
                        referenceNameTrl("AD_Reference_Value_ID")),
                    new Detail("Validation", "(SELECT v.Name FROM AD_Val_Rule v WHERE v.AD_Val_Rule_ID = o.AD_Val_Rule_ID)"),
                    new Detail("Mandatory", "CASE WHEN o.IsMandatory = 'Y' THEN 'Yes' END"),
                    // an @SQL= default shows how the system works inside, not what the column allows
                    new Detail("Default", "CASE WHEN o.DefaultValue LIKE '@SQL=%' THEN NULL ELSE o.DefaultValue END"));
            case LIST_VALUE:
                return List.of(
                    new Detail("Code", "o.Value"),
                    new Detail("List", referenceName("AD_Reference_ID"), referenceNameTrl("AD_Reference_ID")),
                    // what the list is for: the columns that use it, with their names
                    new Detail("Used by", "(SELECT string_agg(u.x, ', ') FROM (SELECT tb.TableName || '.'"
                        + " || c.ColumnName || ' (' || c.Name || ')' AS x FROM AD_Column c JOIN AD_Table tb"
                        + " ON tb.AD_Table_ID = c.AD_Table_ID WHERE c.AD_Reference_Value_ID = o.AD_Reference_ID"
                        + " AND c.IsActive = 'Y' AND tb.IsActive = 'Y' ORDER BY tb.TableName, c.ColumnName LIMIT "
                        + USED_BY + ") u)"));
            case REFERENCE:
                return List.of(
                    new Detail("Type", "CASE o.ValidationType WHEN 'L' THEN 'List' WHEN 'T' THEN 'Table'"
                        + " WHEN 'D' THEN 'Data type' END"),
                    new Detail("Table", "(SELECT tb.TableName FROM AD_Ref_Table rt JOIN AD_Table tb"
                        + " ON tb.AD_Table_ID = rt.AD_Table_ID WHERE rt.AD_Reference_ID = o.AD_Reference_ID)"));
            case VALIDATION_RULE:
                return List.of(new Detail("Rule", "SUBSTRING(o.Code, 1, 1000)"));
            default:
                return List.of();
        }
    }

    /**
     * @return the SQL of the id the rule checks instead of the object ({@link RagAccess.Rule#byParent()}): the window
     *         of a field, the table of a column, the list of a list value; null for the other rules
     */
    public static String accessIdSql(RagAccess.Rule rule) {
        switch (rule) {
            case FIELD:
                return "(SELECT tab.AD_Window_ID FROM AD_Tab tab WHERE tab.AD_Tab_ID = o.AD_Tab_ID)";
            case COLUMN:
                return "o.AD_Table_ID";
            case LIST_VALUE:
                return "o.AD_Reference_ID";
            default:
                return null;
        }
    }

    /**
     * Ids a rule checks besides its parent, stored in the row's metadata under the label: the column of a field, for
     * the role's column access (ADR-067). A row without them is not written.
     */
    public static List<Detail> checkIds(RagAccess.Rule rule) {
        if (rule == RagAccess.Rule.FIELD) {
            return List.of(new Detail(RagAccess.COLUMN_ID, "o.AD_Column_ID"),
                new Detail(RagAccess.COLUMN_TABLE_ID,
                    "(SELECT c.AD_Table_ID FROM AD_Column c WHERE c.AD_Column_ID = o.AD_Column_ID)"));
        }
        return List.of();
    }

    /** @return a condition on alias {@code o} some kinds add: the field's tab and window are active */
    public static String conditionSql(RagAccess.Rule rule) {
        switch (rule) {
            case FIELD:
                return "EXISTS (SELECT 1 FROM AD_Tab tab JOIN AD_Window w ON w.AD_Window_ID = tab.AD_Window_ID"
                    + " WHERE tab.AD_Tab_ID = o.AD_Tab_ID AND tab.IsActive = 'Y' AND w.IsActive = 'Y')";
            case COLUMN:
                return "EXISTS (SELECT 1 FROM AD_Table tb WHERE tb.AD_Table_ID = o.AD_Table_ID AND tb.IsActive = 'Y')";
            default:
                return null;
        }
    }

    /**
     * The SELECT of one kind in one language: key, the id the rule checks, the other ids it checks, text columns
     * (translated ones from {@code _Trl} unless {@code base}), the details, filtered by tenant, IsActive, the kind's
     * condition and the entry's conditions. Parameters: the language ({@link Select#languageParams()} times), the
     * tenant, the values of the entry's conditions.
     */
    public static Select selectSql(Source source, List<TextColumn> columns, List<String> whereColumns, boolean base) {
        String table = source.table();
        String key = table + "_ID";
        String accessId = accessIdSql(source.rule());
        StringBuilder sql = new StringBuilder("SELECT o.").append(key).append(", ")
            .append(accessId == null ? "NULL" : accessId);
        for (Detail id : checkIds(source.rule())) {
            sql.append(", ").append(id.sql());
        }
        int languageParams = 0;
        boolean joinTrl = false;
        for (TextColumn c : columns) {
            if (c.translated() && !base) {
                sql.append(", COALESCE(trl.").append(c.name()).append(", o.").append(c.name()).append(")");
                joinTrl = true;
            } else {
                sql.append(", o.").append(c.name());
            }
        }
        for (Detail detail : details(source.rule())) {
            boolean translated = detail.trlSql() != null && !base && (joinTrl || !detail.trlSql().contains("trl."));
            if (translated && detail.trlComplete()) {
                sql.append(", ").append(detail.trlSql());
                languageParams++;
            } else if (translated) {
                sql.append(", COALESCE(").append(detail.trlSql()).append(", ").append(detail.sql()).append(")");
                languageParams++;
            } else {
                sql.append(", ").append(detail.sql());
            }
        }
        sql.append(" FROM ").append(table).append(" o");
        if (joinTrl) {
            sql.append(" LEFT JOIN ").append(table).append("_Trl trl ON trl.").append(key).append(" = o.").append(key)
                .append(" AND trl.AD_Language = ?");
            languageParams++;
        }
        sql.append(" WHERE o.IsActive = 'Y' AND o.AD_Client_ID = ?");
        String condition = conditionSql(source.rule());
        if (condition != null) {
            sql.append(" AND ").append(condition);
        }
        for (String column : whereColumns) {
            sql.append(" AND o.").append(column).append(" = ?");
        }
        return new Select(sql.append(" ORDER BY o.").append(key).toString(), languageParams);
    }

    /**
     * The text of one object: the kind and the first identifier, then one line per other column with a value, then
     * one line per detail with a value.
     */
    public static String buildText(String kind, List<TextColumn> columns, List<String> values, List<Detail> details,
            List<String> detailValues) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            String value = values.get(i);
            if (value == null || value.isBlank()) {
                continue;
            }
            String label = sb.length() == 0 ? kindLabel(kind) : columnLabel(columns.get(i).name());
            sb.append(label).append(": ").append(value.trim()).append('\n');
        }
        if (sb.length() == 0) {
            return "";
        }
        for (int i = 0; i < details.size(); i++) {
            String value = detailValues.get(i);
            if (value != null && !value.isBlank()) {
                sb.append(details.get(i).label()).append(": ").append(value.trim()).append('\n');
            }
        }
        return sb.toString();
    }

    public static String kindLabel(String kind) {
        switch (kind) {
            case "infowindow":
                return "Info window";
            case "listvalue":
                return "List value";
            case "validationrule":
                return "Validation rule";
            default:
                break;
        }
        return kind.substring(0, 1).toUpperCase(Locale.ROOT) + kind.substring(1);
    }

    public static String columnLabel(String column) {
        switch (column) {
            case "Value":
                return "Code";
            case "TableName":
                return "Table";
            default:
                return column;
        }
    }

    private void ingestSource(Properties ctx, Source source, List<String> languages, EmbeddingStore<TextSegment> store,
            EmbeddingModel embeddingModel, boolean forceRefresh, IngestResult result) {
        int clientId = Env.getAD_Client_ID(ctx);
        String table = source.table();
        List<TextColumn> columns = textColumns(table);
        if (columns.isEmpty()) {
            log.warning("Dictionary source " + source.kind() + ": " + table + " has no text columns; skipped");
            return;
        }
        List<String> whereColumns = new ArrayList<>();
        List<Object> whereValues = new ArrayList<>();
        for (Map.Entry<String, String> w : source.where().entrySet()) {
            String column = dictionaryColumn(table, w.getKey());
            if (column == null) {
                log.warning("Dictionary source " + source.kind() + ": " + table + " has no column " + w.getKey()
                    + "; skipped");
                return;
            }
            whereColumns.add(column);
            whereValues.add(w.getValue());
        }

        List<Detail> details = details(source.rule());
        List<Detail> checkIds = checkIds(source.rule());
        int firstText = 3 + checkIds.size();
        Map<Integer, String> baseTexts = new HashMap<>();
        List<TextSegment> pending = new ArrayList<>(BATCH);
        int embedded = 0;
        int unchanged = 0;
        int sameAsBase = 0;
        for (String language : languages) {
            boolean base = language.equals(languages.get(0));
            Select select = selectSql(source, columns, whereColumns, base);
            PreparedStatement pstmt = null;
            ResultSet rs = null;
            try {
                pstmt = DB.prepareStatement(select.sql(), null);
                int p = 1;
                for (int i = 0; i < select.languageParams(); i++) {
                    pstmt.setString(p++, language);
                }
                pstmt.setInt(p++, clientId);
                for (Object value : whereValues) {
                    pstmt.setObject(p++, value);
                }
                rs = pstmt.executeQuery();
                while (rs.next()) {
                    int id = rs.getInt(1);
                    int accessId = rs.getInt(2);
                    Map<String, Integer> ids = new HashMap<>();
                    for (int i = 0; i < checkIds.size(); i++) {
                        ids.put(checkIds.get(i).label(), rs.getInt(3 + i));
                    }
                    List<String> values = new ArrayList<>(columns.size());
                    for (int i = 0; i < columns.size(); i++) {
                        values.add(rs.getString(firstText + i));
                    }
                    List<String> detailValues = new ArrayList<>(details.size());
                    for (int i = 0; i < details.size(); i++) {
                        detailValues.add(rs.getString(firstText + columns.size() + i));
                    }
                    String text = buildText(source.kind(), columns, values, details, detailValues);
                    if (text.isEmpty()) {
                        result.incrementSkipped();
                        continue;
                    }
                    // translated or not by the object's own text, and the text it borrows (a field's column help): a
                    // translated window or list name in the details alone would give a row in mixed languages
                    List<Detail> own = new ArrayList<>();
                    List<String> ownValues = new ArrayList<>();
                    for (int i = 0; i < details.size(); i++) {
                        if (details.get(i).trlComplete()) {
                            own.add(details.get(i));
                            ownValues.add(detailValues.get(i));
                        }
                    }
                    String ownText = buildText(source.kind(), columns, values, own, ownValues);
                    if (base) {
                        baseTexts.put(id, ownText);
                    } else if (ownText.equals(baseTexts.get(id))) {
                        // not translated: the search falls back to the base language's row (ADR-071)
                        sameAsBase++;
                        result.incrementSkipped();
                        continue;
                    }
                    Metadata metadata = Metadata.from("source_type", SOURCE_TYPE)
                        .put("source_id", String.valueOf(id))
                        .put("source_table", table)
                        .put("entity_type", source.kind())
                        .put("rag_access", source.rule().id())
                        .put("title", firstLine(text))
                        .put("ad_client_id", String.valueOf(clientId))
                        .put("ad_language", language)
                        // another embedding model makes every row stale: its vectors are not comparable
                        .put("embedding_model", String.valueOf(embeddingModel.modelName()));
                    if (source.rule().byParent()) {
                        // the id the rule checks: without it the row would be denied to everyone
                        if (accessId <= 0) {
                            result.incrementSkipped();
                            continue;
                        }
                        metadata.put(RagAccess.ACCESS_ID, String.valueOf(accessId));
                    }
                    if (ids.values().stream().anyMatch(v -> v <= 0)) {
                        result.incrementSkipped();
                        continue;
                    }
                    ids.forEach((k, v) -> metadata.put(k, String.valueOf(v)));
                    TextSegment segment = TextSegment.from(text, metadata);
                    if (!forceRefresh && keepIfUnchanged(segment)) {
                        unchanged++;
                        result.incrementSkipped();
                        continue;
                    }
                    pending.add(segment);
                    if (pending.size() >= BATCH) {
                        embedded += embedBatch(source, pending, store, embeddingModel, result);
                    }
                }
            } catch (SQLException e) {
                log.log(Level.SEVERE, "Failed to query " + source.kind() + " (" + language + ")", e);
                result.addError(source.kind() + " query failed: " + e.getMessage());
            } finally {
                DB.close(rs, pstmt);
                // the rows read before a failed query are stored too
                embedded += embedBatch(source, pending, store, embeddingModel, result);
            }
        }
        log.warning("Dictionary source " + source.kind() + ": " + baseTexts.size() + " objects, " + embedded
            + " rows embedded, " + unchanged + " unchanged, " + sameAsBase + " not translated");
    }

    /**
     * Embeds and stores the pending rows in one call of the model, then empties the list. A failed call is one error
     * for its rows; the run goes on with the next batch, and the clean-up is skipped.
     *
     * @return the rows stored
     */
    private static int embedBatch(Source source, List<TextSegment> pending, EmbeddingStore<TextSegment> store,
            EmbeddingModel embeddingModel, IngestResult result) {
        if (pending.isEmpty()) {
            return 0;
        }
        int stored = 0;
        try {
            List<Embedding> embeddings = embeddingModel.embedAll(pending).content();
            for (int i = 0; i < pending.size(); i++) {
                AIGEmbeddingStore.addBySource(store, embeddings.get(i), pending.get(i));
                stored++;
                result.incrementAdded();
            }
        } catch (Exception e) {
            String first = pending.get(stored).metadata().getString("source_id");
            log.log(Level.WARNING, "Failed to embed " + (pending.size() - stored) + " " + source.kind()
                + " rows from id " + first, e);
            result.addError(source.kind() + " " + (pending.size() - stored) + " rows from id " + first + ": "
                + e.getMessage());
        } finally {
            pending.clear();
        }
        return stored;
    }

    /**
     * Marks the row of the segment as written in this run when it holds the same text and metadata already, so it is
     * neither embedded again nor deleted at the end.
     *
     * @return true when the row was current
     */
    private boolean keepIfUnchanged(TextSegment segment) {
        String hash = AIGEmbeddingStore.sha256(segment.text());
        if (hash == null) {
            return false;
        }
        try {
            return keepRow(segment, hash);
        } catch (Exception e) {
            // embedded again: costs tokens, loses nothing
            log.log(Level.WARNING, "Cannot check row " + segment.metadata().getString("source_id"), e);
            return false;
        }
    }

    private boolean keepRow(TextSegment segment, String hash) {
        return DB.executeUpdateEx("UPDATE " + storeProvider.getTableName() + " SET Updated = now()"
            // the columns are VARCHAR or UUID / JSONB depending on how the table was made: cast as the store does
            + " WHERE AIG_Embedding_UU::text = ? AND TextSegmentHash = ? AND Metadata::jsonb = CAST(? AS jsonb)",
            new Object[] { AIGEmbeddingStore.idFor(segment.metadata()), hash,
                new JSONObject(segment.metadata().toMap()).toString() }, null) > 0;
    }

    private static String firstLine(String text) {
        int newline = text.indexOf('\n');
        String line = newline < 0 ? text : text.substring(0, newline);
        int colon = line.indexOf(": ");
        return colon < 0 ? line : line.substring(colon + 2);
    }

    @Override
    public boolean needsRefresh(Properties ctx) {
        Timestamp lastIngestion = getLastIngestion(ctx);
        if (lastIngestion == null) {
            return true;
        }
        // any listed table or its translation changed since the last run
        StringBuilder sql = new StringBuilder("SELECT MAX(u) FROM (");
        List<String> tables = new ArrayList<>();
        for (Source source : DictionarySources.read(ctx)) {
            if (!tables.contains(source.table())) {
                tables.add(source.table());
            }
        }
        if (tables.isEmpty()) {
            return false;
        }
        for (int i = 0; i < tables.size(); i++) {
            String table = tables.get(i);
            if (i > 0) {
                sql.append(" UNION ALL ");
            }
            sql.append("SELECT MAX(Updated) AS u FROM ").append(table);
            if (!textColumns(table).stream().filter(TextColumn::translated).toList().isEmpty()) {
                sql.append(" UNION ALL SELECT MAX(Updated) FROM ").append(table).append("_Trl");
            }
        }
        sql.append(") updates");
        try {
            Timestamp lastUpdate = DB.getSQLValueTSEx(null, sql.toString());
            return lastUpdate != null && lastUpdate.after(lastIngestion);
        } catch (Exception e) {
            log.log(Level.WARNING, "Failed to check refresh status", e);
            return true;  // Default to refresh if check fails
        }
    }

    @Override
    public Timestamp getLastIngestion(Properties ctx) {
        // the newest row of this source type and tenant: AIG_Embedding is the record of what was ingested (CLD-3136)
        return DB.getSQLValueTSEx(null, "SELECT MAX(Updated) FROM AIG_Embedding WHERE SourceType = ? AND AD_Client_ID = ?",
            SOURCE_TYPE, Env.getAD_Client_ID(ctx));
    }

    /** @return the number of objects of the running tenant (rows: up to this times the number of languages) */
    @Override
    public int getEstimatedCount(Properties ctx) {
        int clientId = Env.getAD_Client_ID(ctx);
        int total = 0;
        for (Source source : DictionarySources.read(ctx)) {
            StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM ").append(source.table())
                .append(" WHERE IsActive = 'Y' AND AD_Client_ID = ?");
            List<Object> params = new ArrayList<>();
            params.add(clientId);
            boolean valid = true;
            for (Map.Entry<String, String> w : source.where().entrySet()) {
                String column = dictionaryColumn(source.table(), w.getKey());
                if (column == null) {
                    valid = false;
                    break;
                }
                sql.append(" AND ").append(column).append(" = ?");
                params.add(w.getValue());
            }
            if (valid) {
                total += Math.max(0, DB.getSQLValueEx(null, sql.toString(), params));
            }
        }
        return total;
    }
}
