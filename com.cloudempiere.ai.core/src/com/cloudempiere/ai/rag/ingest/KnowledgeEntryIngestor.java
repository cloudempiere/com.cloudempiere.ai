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
import java.util.Properties;
import java.util.logging.Level;

import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Reference;

import com.cloudempiere.ai.rag.embedding.AIGEmbeddingStore;
import com.cloudempiere.ai.rag.embedding.IEmbeddingStoreProvider;
import com.cloudempiere.ai.rag.embedding.UsageCountingEmbeddingModel;
import com.cloudempiere.ai.util.EditorJsParser;

import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.store.embedding.EmbeddingStore;

/**
 * Batch ingestor for K_Entry (Knowledge Base) records.
 *
 * <p>This ingestor performs bulk ingestion of existing K_Entry records
 * into the vector store. It's used for:
 * <ul>
 *   <li>Initial population of the embedding store</li>
 *   <li>Full re-indexing when forced</li>
 *   <li>Catch-up for entries without a current row (saved while RAG was off, or before the deploy)</li>
 * </ul>
 *
 * <p>For real-time updates, the {@link com.cloudempiere.ai.event.KEntryEventHandler}
 * handles individual K_Entry changes via the trigger pattern.
 *
 * <p><b>Knowledge Base Structure:</b>
 * <pre>
 * K_Category (top-level categories)
 *   └── K_Topic (topics within category)
 *         └── K_Entry (knowledge entries with EditorJS content)
 * </pre>
 *
 * <p>Reference: ADR-016 (Knowledge Base Agent), ADR-029 (Multi-Tenant AI Access)
 *
 * @author Cloudempiere AI Team
 * @version ADR-016
 * @since v0.12.0
 */
@Component(
    service = IKnowledgeIngestor.class,
    immediate = true,
    property = {
        "service.ranking:Integer=90"  // Lower than ADMetadataIngestor (100)
    }
)
public class KnowledgeEntryIngestor implements IKnowledgeIngestor {

    private static final CLogger log = CLogger.getCLogger(KnowledgeEntryIngestor.class);

    private static final String SOURCE_TYPE = "knowledge_entry";

    /** Entry {@code e} has no embedding row in the language (parameter), or one older than the entry (CLD-3136) */
    private static final String STALE = "NOT EXISTS (SELECT 1 FROM AIG_Embedding x WHERE x.SourceType = '" + SOURCE_TYPE
        + "' AND x.AD_Client_ID = e.AD_Client_ID AND x.SourceID = CAST(e.K_Entry_ID AS VARCHAR)"
        + " AND x.AD_Language = ? AND x.Updated >= e.Updated) ";

    @Reference
    private IEmbeddingStoreProvider storeProvider;

    @Override
    public String getSourceType() {
        return SOURCE_TYPE;
    }

    @Override
    public String getDisplayName() {
        return "Knowledge Base Entries (K_Entry)";
    }

    @Override
    public int getPriority() {
        return 20;  // After AD metadata (10)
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

            // For knowledge entries, we may want to index from the KB client
            // This is controlled by ADR-029 multi-tenant access rules
            int targetClientId = getTargetClientId(ctx, clientId);
            // entries have no language of their own: they are in the tenant's language (CLD-3132)
            String language = AIGEmbeddingStore.tenantLanguage(ctx, targetClientId);

            // Entries without a row, or whose row is older than the entry (saves while RAG was off, the first fill
            // after a deploy); Force Refresh embeds every entry. Rows are replaced in place (one row per entry).
            Timestamp runStart = DB.getSQLValueTSEx(null, "SELECT clock_timestamp()");
            ingestEntries(ctx, store, embeddingModel, result, targetClientId, language, !forceRefresh);

            // Only after a clean run: rows without a language (written before CLD-3132; this run embedded those
            // entries again with it), and with Force Refresh the rows of entries that are gone or inactive
            if (result.getErrors().isEmpty()) {
                int deleted = DB.executeUpdateEx("DELETE FROM " + storeProvider.getTableName()
                    + " WHERE SourceType = ? AND AD_Client_ID = ? AND AD_Language IS NULL",
                    new Object[] { SOURCE_TYPE, targetClientId }, null);
                if (forceRefresh) {
                    deleted += DB.executeUpdateEx("DELETE FROM " + storeProvider.getTableName()
                        + " WHERE SourceType = ? AND AD_Client_ID = ? AND AD_Language = ? AND Updated < ?",
                        new Object[] { SOURCE_TYPE, targetClientId, language, runStart }, null);
                }
                result.setDocumentsDeleted(deleted);
            }


            result.setSuccess(true);

        } catch (Exception e) {
            log.log(Level.SEVERE, "K_Entry ingestion failed", e);
            result.setErrorMessage(e.getMessage());
        }

        if (embeddingModel != null) {
            embeddingModel.record(ctx, "rag-ingest:" + SOURCE_TYPE);
        }
        result.setDurationMs(System.currentTimeMillis() - startTime);
        return result;
    }

    /**
     * Determine target client ID for knowledge ingestion.
     *
     * <p>The logged-in tenant: its entries are embedded and only its users find them. ADR-029's dedicated
     * knowledge tenant is not implemented.
     */
    private int getTargetClientId(Properties ctx, int userClientId) {
        // For now, use the current user's client
        // In production, might need to check if user has access to KB client
        return userClientId;
    }

    /**
     * Ingest K_Entry records into the embedding store.
     */
    private void ingestEntries(Properties ctx, EmbeddingStore<TextSegment> store,
            EmbeddingModel embeddingModel, IngestResult result, int clientId, String language, boolean onlyStale) {

        String sql = buildEntriesQuery(onlyStale);

        PreparedStatement pstmt = null;
        ResultSet rs = null;
        try {
            pstmt = DB.prepareStatement(sql, null);
            int paramIdx = 1;
            pstmt.setInt(paramIdx++, clientId);
            if (onlyStale) {
                pstmt.setString(paramIdx++, language);
            }
            rs = pstmt.executeQuery();
            while (rs.next()) {
                try {
                    String text = buildEntryText(rs);
                    if (text == null || text.trim().isEmpty()) {
                        result.incrementSkipped();
                        continue;
                    }

                    int entryId = rs.getInt("K_Entry_ID");
                    String name = rs.getString("Name");
                    String topicName = rs.getString("TopicName");
                    String typeName = rs.getString("TypeName");

                    Metadata metadata = Metadata.from("source_type", SOURCE_TYPE)
                        .put("source_id", String.valueOf(entryId))
                        .put("source_table", "K_Entry")
                        .put("entity_type", "knowledge")
                        .put("title", name)
                        .put("ad_client_id", String.valueOf(clientId))
                        .put("ad_language", language)
                        // the search hides entries of organizations the role cannot access (RagAccess)
                        .put("ad_org_id", String.valueOf(rs.getInt("AD_Org_ID")));

                    if (topicName != null) {
                        metadata.put("topic", topicName);
                    }
                    if (typeName != null) {
                        metadata.put("type", typeName);
                    }

                    TextSegment segment = TextSegment.from(text, metadata);
                    Embedding embedding = embeddingModel.embed(segment).content();
                    AIGEmbeddingStore.addBySource(store, embedding, segment);

                    result.incrementAdded();

                    if (result.getDocumentsAdded() % 50 == 0) {
                        log.info("Ingested " + result.getDocumentsAdded() + " K_Entry records...");
                    }

                } catch (Exception e) {
                    log.log(Level.WARNING, "Failed to ingest K_Entry", e);
                    result.addError("K_Entry: " + e.getMessage());
                }
            }
        } catch (SQLException e) {
            log.log(Level.SEVERE, "Failed to query K_Entry records", e);
            result.addError("K_Entry query failed: " + e.getMessage());
        } finally {
            DB.close(rs, pstmt);
        }

        log.info("Ingested " + result.getDocumentsAdded() + " K_Entry records, " +
                result.getDocumentsSkipped() + " skipped");
    }

    /**
     * Build SQL query for K_Entry records.
     */
    private String buildEntriesQuery(boolean onlyStale) {
        StringBuilder sql = new StringBuilder();
        sql.append("SELECT e.K_Entry_ID, e.AD_Org_ID, e.Name, e.TextMsg, e.Keywords, e.Description, ");
        sql.append("       t.Name as TopicName, NULL as CategoryName, ");
        sql.append("       kt.Name as TypeName ");
        sql.append("FROM K_Entry e ");
        sql.append("LEFT JOIN K_Topic t ON e.K_Topic_ID = t.K_Topic_ID ");
        // K_Topic has no category: entries get categories through K_EntryCategory (left out)
        sql.append("LEFT JOIN K_Type kt ON e.K_Type_ID = kt.K_Type_ID ");
        sql.append("WHERE e.IsActive = 'Y' ");
        sql.append("  AND e.AD_Client_ID = ? ");

        if (onlyStale) {
            sql.append("  AND ").append(STALE);
        }

        sql.append("ORDER BY e.K_Entry_ID");

        return sql.toString();
    }

    /**
     * Build text content for embedding from result set.
     */
    private String buildEntryText(ResultSet rs) throws SQLException {
        StringBuilder sb = new StringBuilder();

        String name = rs.getString("Name");
        String textMsg = rs.getString("TextMsg");
        String keywords = rs.getString("Keywords");
        String description = rs.getString("Description");
        String topicName = rs.getString("TopicName");
        String categoryName = rs.getString("CategoryName");
        String typeName = rs.getString("TypeName");

        // Title
        if (name != null && !name.isEmpty()) {
            sb.append("Title: ").append(name).append("\n");
        }

        // Topic and Category context
        if (categoryName != null) {
            sb.append("Category: ").append(categoryName).append("\n");
        }
        if (topicName != null) {
            sb.append("Topic: ").append(topicName).append("\n");
        }
        if (typeName != null) {
            sb.append("Type: ").append(typeName).append("\n");
        }

        // Keywords
        if (keywords != null && !keywords.isEmpty()) {
            sb.append("Keywords: ").append(keywords).append("\n");
        }

        // Description (short summary)
        if (description != null && !description.isEmpty()) {
            sb.append("Summary: ").append(description).append("\n");
        }

        // Main content
        if (textMsg != null && !textMsg.isEmpty()) {
            String content = parseTextMsg(textMsg);
            if (content != null && !content.isEmpty()) {
                sb.append("\nContent:\n").append(content);
            }
        }

        return sb.toString().trim();
    }

    /**
     * Parse TextMsg field - handles EditorJS JSON or plain text.
     */
    private String parseTextMsg(String textMsg) {
        if (textMsg == null || textMsg.isEmpty()) {
            return null;
        }

        // Check if it's EditorJS JSON format
        String trimmed = textMsg.trim();
        if (trimmed.startsWith("{") && trimmed.contains("\"blocks\"")) {
            try {
                String markdown = EditorJsParser.parseToMarkdown(textMsg);
                if (markdown != null && !markdown.isEmpty()) {
                    return markdown;
                }
            } catch (Exception e) {
                log.log(Level.FINE, "EditorJS parsing failed, using raw text", e);
            }
        }

        return textMsg;
    }

    @Override
    public boolean needsRefresh(Properties ctx) {
        // an entry without a row or with an older one: also entries saved while RAG was off
        int clientId = getTargetClientId(ctx, Env.getAD_Client_ID(ctx));
        return DB.getSQLValueEx(null, "SELECT COUNT(*) FROM K_Entry e WHERE e.IsActive = 'Y' AND e.AD_Client_ID = ? AND "
            + STALE, clientId, AIGEmbeddingStore.tenantLanguage(ctx, clientId)) > 0;
    }

    @Override
    public Timestamp getLastIngestion(Properties ctx) {
        // the newest row of this source type and tenant: AIG_Embedding is the record of what was ingested (CLD-3136)
        return DB.getSQLValueTSEx(null, "SELECT MAX(Updated) FROM AIG_Embedding WHERE SourceType = ? AND AD_Client_ID = ?",
            SOURCE_TYPE, Env.getAD_Client_ID(ctx));
    }

    @Override
    public int getEstimatedCount(Properties ctx) {
        int clientId = Env.getAD_Client_ID(ctx);

        String sql = "SELECT COUNT(*) FROM K_Entry WHERE IsActive = 'Y' AND AD_Client_ID = ?";

        PreparedStatement pstmt = null;
        ResultSet rs = null;
        try {
            pstmt = DB.prepareStatement(sql, null);
            pstmt.setInt(1, clientId);
            rs = pstmt.executeQuery();
            if (rs.next()) {
                return rs.getInt(1);
            }
        } catch (SQLException e) {
            log.log(Level.FINE, "Failed to get estimated count", e);
        } finally {
            DB.close(rs, pstmt);
        }

        return 0;
    }
}
