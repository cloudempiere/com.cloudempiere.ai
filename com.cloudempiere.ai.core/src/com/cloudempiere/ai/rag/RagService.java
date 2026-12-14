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

import com.cloudempiere.ai.settings.AISettings;
import static dev.langchain4j.store.embedding.filter.MetadataFilterBuilder.metadataKey;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Level;

import org.compiere.util.CLogger;
import org.compiere.util.Env;
import org.osgi.service.component.annotations.Activate;
import org.osgi.service.component.annotations.Component;
import org.osgi.service.component.annotations.Deactivate;
import org.osgi.service.component.annotations.Reference;
import org.osgi.service.component.annotations.ReferenceCardinality;
import org.osgi.service.component.annotations.ReferencePolicy;

import com.cloudempiere.ai.rag.dto.SearchResult;
import com.cloudempiere.ai.rag.embedding.IEmbeddingStoreProvider;
import com.cloudempiere.ai.rag.embedding.UsageCountingEmbeddingModel;
import com.cloudempiere.ai.rag.ingest.IKnowledgeIngestor;
import com.cloudempiere.ai.rag.ingest.IngestResult;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.filter.Filter;

/**
 * Core RAG service for knowledge retrieval.
 *
 * <p>Combines:
 * <ul>
 *   <li>EmbeddingStoreProvider for persistent vector storage</li>
 *   <li>The System provider's embedding model, the same for every tenant (ADR-066)</li>
 *   <li>Tenant filter in SQL (own tenant and System), then the role check per chunk ({@link RagAccess})</li>
 *   <li>KnowledgeIngestors for populating the store</li>
 * </ul>
 *
 * <p>Reference: idempiere-cli RagService
 *
 * @author Cloudempiere AI Team
 * @version ADR-012
 * @since v0.11.0
 */
@Component(
    service = IRagService.class,
    immediate = true,
    property = {
        "service.ranking:Integer=100"
    }
)
public class RagService implements IRagService {

    private static final CLogger log = CLogger.getCLogger(RagService.class);

    /** Search fetches this many times the results asked for, so dropping chunks the role cannot read leaves enough */
    private static final int ROLE_FILTER_HEADROOM = 3;

    /** Embedding store provider */
    @Reference
    private IEmbeddingStoreProvider storeProvider;

    /** Registered knowledge ingestors */
    private final List<IKnowledgeIngestor> ingestors = new CopyOnWriteArrayList<>();

    @Activate
    public void activate() {
        log.info("RagService activated");
    }

    @Deactivate
    public void deactivate() {
        log.info("RagService deactivated");
    }

    /**
     * Bind a knowledge ingestor (OSGi DS).
     */
    @Reference(
        cardinality = ReferenceCardinality.MULTIPLE,
        policy = ReferencePolicy.DYNAMIC
    )
    public void bindIngestor(IKnowledgeIngestor ingestor) {
        ingestors.add(ingestor);
        log.info("Registered knowledge ingestor: " + ingestor.getSourceType());
    }

    /**
     * Unbind a knowledge ingestor (OSGi DS).
     */
    public void unbindIngestor(IKnowledgeIngestor ingestor) {
        ingestors.remove(ingestor);
        log.info("Unregistered knowledge ingestor: " + ingestor.getSourceType());
    }

    @Override
    public List<SearchResult> search(Properties ctx, String query, String sourceFilter, int maxResults) {
        return search(ctx, query, sourceFilter, null, maxResults);
    }

    /**
     * @param extraFilter a further metadata filter, e.g. on {@code entity_type}; null for none
     */
    private List<SearchResult> search(Properties ctx, String query, String sourceFilter, Filter extraFilter,
            int maxResults) {
        List<SearchResult> results = new ArrayList<>();

        if (!isAvailable()) {
            log.warning("RAG service not available - embedding model or store not configured");
            return results;
        }

        try {
            UsageCountingEmbeddingModel model = getEmbeddingModel(ctx);
            if (model == null) {
                log.warning("No embedding model available");
                return results;
            }

            EmbeddingStore<TextSegment> store = storeProvider.getStore();

            // Generate query embedding
            Embedding queryEmbedding = model.embed(query).content();
            model.record(ctx, "rag-search");

            // Build filter
            Filter filter = buildFilter(ctx, sourceFilter);
            if (extraFilter != null) {
                filter = filter.and(extraFilter);
            }

            // The user's language first, then the other languages (and rows without one) for the places left: a
            // record found in the user's language is not repeated in another (CLD-3132, ADR-071). The second query
            // leaves the user's language out, so its rows cannot take the places meant for other languages.
            Set<String> seen = new HashSet<>();
            String language = Env.getAD_Language(ctx);
            Filter inLanguage = languageFilter(filter, language, true);
            int hidden = collect(ctx, store.search(request(ctx, queryEmbedding, inLanguage, maxResults)), results, seen,
                maxResults);
            if (results.size() < maxResults) {
                Filter otherLanguages = languageFilter(filter, language, false);
                hidden += collect(ctx, store.search(request(ctx, queryEmbedding, otherLanguages, maxResults)), results,
                    seen, maxResults);
            }

            log.fine("RAG search: query='" + truncate(query, 50) + "', filter=" + sourceFilter +
                    ", results=" + results.size() + ", hidden by role=" + hidden);

        } catch (Exception e) {
            log.log(Level.SEVERE, "RAG search failed: " + e.getMessage(), e);
        }

        return results;
    }

    /**
     * The search filter for the first query ({@code mine}: rows in the user's language) or the fallback (rows in other
     * languages and rows without one). Public for the tests (CLD-3132, ADR-071).
     */
    public static Filter languageFilter(Filter filter, String language, boolean mine) {
        return filter.and(mine ? metadataKey("ad_language").isEqualTo(language)
            : metadataKey("ad_language").isNotEqualTo(language));
    }

    /** Fetches more than asked: chunks the role cannot read are dropped in {@link #collect} (CLD-3136) */
    private EmbeddingSearchRequest request(Properties ctx, Embedding queryEmbedding, Filter filter, int maxResults) {
        return EmbeddingSearchRequest.builder()
            .queryEmbedding(queryEmbedding)
            .maxResults(maxResults * ROLE_FILTER_HEADROOM)
            .minScore(AISettings.ragMinScore(ctx))
            .filter(filter)
            .build();
    }

    /**
     * Adds the matches the role may read and that are not in {@code seen} yet, up to {@code maxResults}.
     *
     * @return the number of matches hidden by the role
     */
    private int collect(Properties ctx, EmbeddingSearchResult<TextSegment> searchResult, List<SearchResult> results,
            Set<String> seen, int maxResults) {
        int hidden = 0;
        for (EmbeddingMatch<TextSegment> match : searchResult.matches()) {
            if (results.size() >= maxResults) {
                break;
            }
            TextSegment segment = match.embedded();
            Map<String, Object> meta = segment.metadata().toMap();
            Object table = meta.get("source_table");
            Object id = meta.get("source_id");
            String key = table == null || id == null ? match.embeddingId()
                : meta.get("ad_client_id") + "/" + table + "/" + id;
            if (!seen.add(key)) {
                continue;
            }
            if (!RagAccess.canRead(ctx, meta)) {
                hidden++;
                continue;
            }
            results.add(SearchResult.builder()
                .id(match.embeddingId())
                .title(extractTitle(segment))
                .content(segment.text())
                .sourceType(getMetadataString(segment, "source_type"))
                .sourceId(getMetadataString(segment, "source_id"))
                .score(match.score())
                .metadata(meta)
                .build());
        }
        return hidden;
    }

    /**
     * Build metadata filter for search.
     */
    private Filter buildFilter(Properties ctx, String sourceFilter) {
        int clientId = Env.getAD_Client_ID(ctx);

        // Tenant: the user's own chunks and System's shared ones (AD metadata ingested by System)
        Filter clientFilter = metadataKey("ad_client_id").isIn(String.valueOf(clientId), "0");

        // Source type filter (optional)
        if (sourceFilter != null && !sourceFilter.isEmpty()) {
            Filter sourceTypeFilter = metadataKey("source_type").isEqualTo(sourceFilter);
            return clientFilter.and(sourceTypeFilter);
        }

        return clientFilter;
    }

    /**
     * Extract title from segment metadata.
     */
    private String extractTitle(TextSegment segment) {
        String title = getMetadataString(segment, "title");
        if (title != null && !title.isEmpty()) {
            return title;
        }
        // Use first line of text as title
        String text = segment.text();
        int newlineIdx = text.indexOf('\n');
        if (newlineIdx > 0 && newlineIdx < 100) {
            return text.substring(0, newlineIdx);
        }
        return truncate(text, 60);
    }

    /**
     * Get metadata value as string.
     */
    private String getMetadataString(TextSegment segment, String key) {
        return segment.metadata().getString(key);
    }

    @Override
    public String findADEntity(Properties ctx, String entityName, String entityType) {
        // the kind of object, as the dictionary ingestion names it (ADR-072): "Info Window" -> infowindow
        String kind = entityKind(entityType);
        Filter kindFilter = kind == null ? null : metadataKey("entity_type").isEqualTo(kind);
        String query = (kind == null ? "" : entityType + " ") + entityName;

        List<SearchResult> results = search(ctx, query, RagAccess.DICTIONARY_SOURCE_TYPE, kindFilter, 3);
        String what = kind == null ? "object" : entityType;

        if (results.isEmpty()) {
            return "No " + what + " found matching '" + entityName + "'";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("Found ").append(results.size()).append(" matching ").append(what).append("(s):\n\n");

        for (SearchResult result : results) {
            sb.append(result.toFormattedString()).append("\n\n");
        }

        return sb.toString();
    }

    /**
     * @return the kind of a findADEntity type: lower case without spaces, dashes and underscores; null for none
     *         ("", "any", "all")
     */
    public static String entityKind(String entityType) {
        if (entityType == null) {
            return null;
        }
        String kind = entityType.toLowerCase(java.util.Locale.ROOT).replaceAll("[\\s_-]", "");
        return kind.isEmpty() || "any".equals(kind) || "all".equals(kind) ? null : kind;
    }

    @Override
    public String lookupGlossary(Properties ctx, String term) {
        List<SearchResult> results = search(ctx, term, "glossary", 3);

        if (results.isEmpty()) {
            return "No glossary entry found for '" + term + "'. " +
                   "This term may not be defined in the knowledge base.";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("**Glossary: ").append(term).append("**\n\n");

        for (SearchResult result : results) {
            sb.append(result.getContent()).append("\n\n");
        }

        return sb.toString();
    }

    @Override
    public ContentRetriever getContentRetriever(Properties ctx) {
        if (!isAvailable()) {
            log.warning("Creating fallback ContentRetriever (no embeddings)");
            return query -> List.of();
        }

        // through search(), so the tenant filter and the role check apply (CLD-3136)
        return query -> search(ctx, query.text(), null, AISettings.ragMaxResults(ctx)).stream()
            .map(r -> Content.from(TextSegment.from(r.getContent(), r.getMetadata() == null ? new Metadata() : Metadata.from(r.getMetadata()))))
            .toList();
    }

    @Override
    public Map<String, IngestResult> ingestAll(Properties ctx, boolean forceRefresh) {
        log.info("Starting full knowledge ingestion, forceRefresh=" + forceRefresh);
        long startTime = System.currentTimeMillis();
        int totalIngested = 0;
        Map<String, IngestResult> results = new LinkedHashMap<>();

        for (IKnowledgeIngestor ingestor : ingestors) {
            try {
                if (forceRefresh || ingestor.needsRefresh(ctx)) {
                    IngestResult result = ingestor.ingest(ctx, forceRefresh);
                    results.put(ingestor.getSourceType(), result);
                    totalIngested += result.getDocumentsAdded();
                    log.info("Ingested " + ingestor.getSourceType() + ": " + result);
                } else {
                    log.fine("Skipping " + ingestor.getSourceType() + " (up to date)");
                }
            } catch (Exception e) {
                // reported, so the process fails the run instead of leaving the source out
                log.log(Level.SEVERE, "Ingestion failed for " + ingestor.getSourceType(), e);
                results.put(ingestor.getSourceType(), IngestResult.failed(String.valueOf(e.getMessage())));
            }
        }

        long duration = System.currentTimeMillis() - startTime;
        log.warning("Knowledge ingestion complete: " + totalIngested + " documents in " + duration + "ms");
        return results;
    }

    @Override
    public IngestResult ingestSource(Properties ctx, String sourceType, boolean forceRefresh) {
        IKnowledgeIngestor ingestor = findIngestor(sourceType);
        if (ingestor == null) {
            log.warning("No ingestor found for source type: " + sourceType);
            return null;
        }

        IngestResult result = ingestor.ingest(ctx, forceRefresh);
        log.warning("Ingested " + sourceType + ": " + result);
        return result;
    }

    @Override
    public String getUnavailableReason() {
        return storeProvider == null ? "embedding store not bound" : storeProvider.getUnavailableReason();
    }

    /**
     * Find ingestor by source type.
     */
    private IKnowledgeIngestor findIngestor(String sourceType) {
        return ingestors.stream()
            .filter(i -> i.getSourceType().equals(sourceType))
            .findFirst()
            .orElse(null);
    }

    @Override
    public Map<String, Object> getStats(Properties ctx) {
        Map<String, Object> stats = new HashMap<>();

        int clientId = Env.getAD_Client_ID(ctx);
        stats.put("clientId", clientId);
        stats.put("available", isAvailable());
        stats.put("registeredIngestors", ingestors.size());
        stats.put("sourceTypes", getSourceTypes());

        if (storeProvider != null) {
            stats.putAll(storeProvider.getStatistics(clientId));
        }

        return stats;
    }

    @Override
    public boolean isAvailable() {
        return storeProvider != null && storeProvider.isAvailable();
    }

    @Override
    public List<String> getSourceTypes() {
        List<String> types = new ArrayList<>();
        for (IKnowledgeIngestor ingestor : ingestors) {
            types.add(ingestor.getSourceType());
        }
        return types;
    }

    /** The RAG embedding model (System provider, ADR-066) with a fresh usage counter; the factory caches the client */
    private UsageCountingEmbeddingModel getEmbeddingModel(Properties ctx) {
        return UsageCountingEmbeddingModel.forRag(ctx);
    }

    /**
     * Truncate string for logging.
     */
    private String truncate(String s, int maxLen) {
        if (s == null) return null;
        if (s.length() <= maxLen) return s;
        return s.substring(0, maxLen) + "...";
    }
}
