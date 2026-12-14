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

    /** A text column of a dictionary table. */
    public record TextColumn(String name, boolean translated) {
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
     *         Help; translated only when the table has a {@code _Trl} table
     */
    public static List<TextColumn> textColumns(String tableName) {
        boolean hasTrl = DB.getSQLValueEx(null, "SELECT COUNT(*) FROM AD_Table WHERE UPPER(TableName)=UPPER(?)",
            tableName + "_Trl") > 0;
        List<TextColumn> columns = new ArrayList<>();
        String sql = "SELECT c.ColumnName, c.IsTranslated FROM AD_Column c"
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
                    columns.add(new TextColumn(name, hasTrl && "Y".equals(rs.getString(2))));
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

    /**
     * A detail some kinds add: the table a window (its first tab), info window or workflow works on. Fixed SQL per
     * rule, on alias {@code o}.
     */
    public static String detailSql(RagAccess.Rule rule) {
        switch (rule) {
            case WINDOW:
                return "(SELECT tb.TableName FROM AD_Tab tab JOIN AD_Table tb ON tb.AD_Table_ID = tab.AD_Table_ID"
                    + " WHERE tab.AD_Window_ID = o.AD_Window_ID AND tab.IsActive = 'Y'"
                    + " ORDER BY tab.TabLevel, tab.SeqNo LIMIT 1)";
            case INFO_WINDOW:
            case WORKFLOW:
                return "(SELECT tb.TableName FROM AD_Table tb WHERE tb.AD_Table_ID = o.AD_Table_ID)";
            default:
                return null;
        }
    }

    /**
     * The SELECT of one kind in one language: key, text columns (translated ones from {@code _Trl} unless
     * {@code base}), the detail, filtered by tenant, IsActive and the entry's conditions.
     */
    public static String selectSql(Source source, List<TextColumn> columns, List<String> whereColumns, boolean base) {
        String table = source.table();
        String key = table + "_ID";
        StringBuilder sql = new StringBuilder("SELECT o.").append(key);
        boolean joinTrl = false;
        for (TextColumn c : columns) {
            if (c.translated() && !base) {
                sql.append(", COALESCE(trl.").append(c.name()).append(", o.").append(c.name()).append(")");
                joinTrl = true;
            } else {
                sql.append(", o.").append(c.name());
            }
        }
        String detail = detailSql(source.rule());
        sql.append(", ").append(detail == null ? "NULL" : detail);
        sql.append(" FROM ").append(table).append(" o");
        if (joinTrl) {
            sql.append(" LEFT JOIN ").append(table).append("_Trl trl ON trl.").append(key).append(" = o.").append(key)
                .append(" AND trl.AD_Language = ?");
        }
        sql.append(" WHERE o.IsActive = 'Y' AND o.AD_Client_ID = ?");
        for (String column : whereColumns) {
            sql.append(" AND o.").append(column).append(" = ?");
        }
        return sql.append(" ORDER BY o.").append(key).toString();
    }

    /**
     * The text of one object: the kind and the first identifier, then one line per other column with a value, then
     * the detail.
     */
    public static String buildText(String kind, List<TextColumn> columns, List<String> values, String detail) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < columns.size(); i++) {
            String value = values.get(i);
            if (value == null || value.isBlank()) {
                continue;
            }
            String label = sb.length() == 0 ? kindLabel(kind) : columnLabel(columns.get(i).name());
            sb.append(label).append(": ").append(value.trim()).append('\n');
        }
        if (sb.length() > 0 && detail != null && !detail.isBlank()) {
            sb.append("Table: ").append(detail).append('\n');
        }
        return sb.toString();
    }

    public static String kindLabel(String kind) {
        if ("infowindow".equals(kind)) {
            return "Info window";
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

        Map<Integer, String> baseTexts = new HashMap<>();
        int embedded = 0;
        int unchanged = 0;
        int sameAsBase = 0;
        for (String language : languages) {
            boolean base = language.equals(languages.get(0));
            String sql = selectSql(source, columns, whereColumns, base);
            PreparedStatement pstmt = null;
            ResultSet rs = null;
            try {
                pstmt = DB.prepareStatement(sql, null);
                int p = 1;
                if (sql.contains("trl.AD_Language = ?")) {
                    pstmt.setString(p++, language);
                }
                pstmt.setInt(p++, clientId);
                for (Object value : whereValues) {
                    pstmt.setObject(p++, value);
                }
                rs = pstmt.executeQuery();
                while (rs.next()) {
                    int id = rs.getInt(1);
                    List<String> values = new ArrayList<>(columns.size());
                    for (int i = 0; i < columns.size(); i++) {
                        values.add(rs.getString(i + 2));
                    }
                    String text = buildText(source.kind(), columns, values, rs.getString(columns.size() + 2));
                    if (text.isEmpty()) {
                        result.incrementSkipped();
                        continue;
                    }
                    if (base) {
                        baseTexts.put(id, text);
                    } else if (text.equals(baseTexts.get(id))) {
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
                    TextSegment segment = TextSegment.from(text, metadata);
                    try {
                        if (!forceRefresh && keepIfUnchanged(segment)) {
                            unchanged++;
                            result.incrementSkipped();
                            continue;
                        }
                        Embedding embedding = embeddingModel.embed(segment).content();
                        AIGEmbeddingStore.addBySource(store, embedding, segment);
                        embedded++;
                        result.incrementAdded();
                    } catch (Exception e) {
                        log.log(Level.WARNING, "Failed to ingest " + source.kind() + " " + id, e);
                        result.addError(source.kind() + " " + id + ": " + e.getMessage());
                    }
                }
            } catch (SQLException e) {
                log.log(Level.SEVERE, "Failed to query " + source.kind() + " (" + language + ")", e);
                result.addError(source.kind() + " query failed: " + e.getMessage());
            } finally {
                DB.close(rs, pstmt);
            }
        }
        log.warning("Dictionary source " + source.kind() + ": " + baseTexts.size() + " objects, " + embedded
            + " rows embedded, " + unchanged + " unchanged, " + sameAsBase + " not translated");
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
