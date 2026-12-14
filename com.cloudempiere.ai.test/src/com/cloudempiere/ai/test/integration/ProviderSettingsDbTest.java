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
package com.cloudempiere.ai.test.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Properties;
import java.util.function.Supplier;

import org.adempiere.util.ServerContext;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.idempiere.test.AbstractTestCase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.cloudempiere.ai.model.MAIProvider;
import com.cloudempiere.ai.provider.langchain4j.LangChain4jProviderFactory;
import com.cloudempiere.ai.settings.AIDatasets;
import com.cloudempiere.ai.settings.AIDefaults;
import com.cloudempiere.ai.settings.AISettings;
import com.cloudempiere.ai.settings.ProviderSettings;
import com.cloudempiere.ai.test.categories.IntegrationTest;
import com.cloudempiere.core.base.dataset.Anchor;
import com.cloudempiere.core.base.dataset.Caller;
import com.cloudempiere.core.base.dataset.Datasets;
import com.cloudempiere.core.base.dataset.DocumentDataset;
import com.cloudempiere.core.base.dataset.Outcome;
import com.cloudempiere.core.base.dataset.StoredDocument;

/**
 * AI settings as AD_Dataset documents (CLD-3146, ADR-069): ai.provider on a provider, ai.settings on role, organization
 * and tenant. Needs migration 202612121600_CLD-3146.
 *
 * <p>The reader reads without a transaction, as at run time, so the documents are written outside the test transaction
 * and deleted after each test.
 */
@IntegrationTest
@DisplayName("AI settings as AD_Dataset documents")
class ProviderSettingsDbTest extends AbstractTestCase {

    private static final int SUPER_USER = 100;
    private static final int SYSTEM_ROLE = 0;

    /** Removes what a test wrote outside the test transaction, newest first: documents through the dataset API */
    private final List<Runnable> cleanup = new ArrayList<>();

    /** Deletes a document this test wrote, at its current revision */
    private static boolean delete(DocumentDataset document) {
        Outcome outcome = document.delete(document.read().map(StoredDocument::getRevision).orElse(0), Caller.ADMIN);
        assertThat(outcome.isOk()).as("cleanup: " + outcome.getErrors()).isTrue();
        return true;
    }

    @AfterEach
    void removeDocuments() {
        AssertionError failed = null;
        for (int i = cleanup.size() - 1; i >= 0; i--) {
            try { // every step runs, so one failure leaves no other row behind
                cleanup.get(i).run();
            } catch (RuntimeException | AssertionError e) {
                if (failed == null) {
                    failed = new AssertionError("cleanup failed", e);
                } else {
                    failed.addSuppressed(e);
                }
            }
        }
        cleanup.clear();
        AIDatasets.reset();
        if (failed != null) {
            throw failed;
        }
    }

    /** Runs as System: a System provider and its System document are written in a System session only */
    private static <T> T asSystem(Supplier<T> task) {
        Properties current = ServerContext.getCurrentInstance(); // the real one: Env.getCtx() is a wrapper of it
        Properties ctx = new Properties();
        ctx.putAll(current);
        Env.setContext(ctx, Env.AD_CLIENT_ID, 0);
        Env.setContext(ctx, Env.AD_ORG_ID, 0);
        Env.setContext(ctx, Env.AD_USER_ID, SUPER_USER);
        Env.setContext(ctx, Env.AD_ROLE_ID, SYSTEM_ROLE);
        ServerContext.setCurrentInstance(ctx);
        try {
            return task.get();
        } finally {
            ServerContext.setCurrentInstance(current);
        }
    }

    /**
     * Writes a document through the dataset API as the Dataset window would (CLD-3148), outside the test transaction
     * so the reader, which uses none, sees it.
     */
    private Outcome write(String table, int recordId, String name, String schemaUri, String json) {
        DocumentDataset document = Datasets.document(Anchor.of(table, recordId, null), name, null);
        Outcome outcome = document.write(schemaUri, json, 0, Caller.ADMIN);
        if (outcome.isOk()) {
            cleanup.add(() -> delete(document));
        }
        AIDatasets.reset();
        return outcome;
    }

    private void document(String table, int recordId, String name, String schemaUri, String json) {
        Outcome outcome = write(table, recordId, name, schemaUri, json);
        assertThat(outcome.isOk()).as(table + " " + name + ": " + outcome.getErrors()).isTrue();
    }

    /** A provider saved outside the test transaction: a document needs its anchor record to exist */
    private MAIProvider provider(String name, String type) {
        MAIProvider provider = new MAIProvider(Env.getCtx(), 0, null);
        provider.setName(name);
        provider.setAIGProviderType(type);
        provider.setAD_User_ID(Env.getAD_User_ID(Env.getCtx()));
        provider.saveEx();
        cleanup.add(() -> provider.deleteEx(true));
        return provider;
    }

    @Test
    void bothSchemasAreInstalled() {
        String sql = "SELECT COUNT(*) FROM AD_JsonSchema WHERE JsonSchemaURI=? AND IsActive='Y' AND IsJsonSchemaPublished='Y'";
        assertThat(DB.getSQLValueEx(null, sql, ProviderSettings.SCHEMA_URI)).isEqualTo(1);
        assertThat(DB.getSQLValueEx(null, sql, AISettings.SCHEMA_URI)).isEqualTo(1);
    }

    @Test
    void providerSettingsComeFromItsDocument() {
        MAIProvider provider = provider("CLD-3146 test provider", MAIProvider.AIGPROVIDERTYPE_AWSBedrock);
        assertThat(provider.getProviderSettings()).isEqualTo(ProviderSettings.DEFAULTS);

        document("AIG_Provider", provider.getAIG_Provider_ID(), AIDatasets.PROVIDER_DOCUMENT,
            ProviderSettings.SCHEMA_URI, "{\"thinking\":\"on\",\"effort\":\"low\",\"region\":\"eu-central-1\",\"logRequests\":true}");
        ProviderSettings settings = provider.getProviderSettings();
        assertThat(settings.budgetThinking()).isTrue();
        assertThat(settings.thinkingBudget()).isEqualTo(2048);
        assertThat(settings.region()).isEqualTo("eu-central-1");
        assertThat(settings.logRequests()).isTrue();
        assertThat(settings.maxTokens()).as("not set: the factory applies its default").isNull();
        assertThat(settings.answerMaxTokens()).isEqualTo(AIDefaults.MAX_TOKENS);
    }

    @Test
    void aDocumentOfAnotherTenantIsIgnored() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        MAIProvider provider = provider("CLD-3148 tenant document", MAIProvider.AIGPROVIDERTYPE_Ollama);
        document("AIG_Provider", provider.get_ID(), AIDatasets.PROVIDER_DOCUMENT, ProviderSettings.SCHEMA_URI,
            "{\"maxTokens\":2048}");
        LinkedHashMap<String, Integer> anchors = new LinkedHashMap<>();
        anchors.put("AIG_Provider", provider.get_ID());
        assertThat(AIDatasets.resolve(Env.getCtx(), clientId, AIDatasets.PROVIDER_DOCUMENT, AIDatasets.PROVIDER_SCHEMA, anchors)
            .isSet("maxTokens")).isTrue();
        assertThat(AIDatasets.resolve(Env.getCtx(), 0, AIDatasets.PROVIDER_DOCUMENT, AIDatasets.PROVIDER_SCHEMA, anchors)
            .isSet("maxTokens")).as("System reads only System documents").isFalse();
        assertThat(Env.getAD_Client_ID(Env.getCtx())).as("the thread's tenant is back").isEqualTo(clientId);
        assertThat(AIDatasets.resolve(Env.getCtx(), clientId + 1, AIDatasets.PROVIDER_DOCUMENT, AIDatasets.PROVIDER_SCHEMA, anchors)
            .failed()).as("another tenant's documents are never read").isTrue();
    }

    @Test
    void theCallersContextCountsOnAThreadOfAnotherTenant() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        document("AD_Client", clientId, AIDatasets.SETTINGS_DOCUMENT, AISettings.SCHEMA_URI, "{\"queryMaxRows\":7}");
        Properties caller = new Properties();
        caller.putAll(Env.getCtx()); // what a chat captures before LangChain4j calls a tool on its own thread
        // the thread's own context is System, as on a LangChain4j callback thread; the cache is cold
        assertThat(asSystem(() -> AISettings.queryMaxRows(caller))).as("the tenant's limit, not the default")
            .isEqualTo(7);
        AIDatasets.reset();
        assertThat(asSystem(() -> AISettings.queryMaxRows(caller))).isEqualTo(7);
        AIDatasets.reset();
        assertThat(asSystem(() -> AISettings.queryMaxRows(clientId))).as("a tenant named by its ID").isEqualTo(7);
        MAIProvider provider = provider("CLD-3132 provider read on another thread", MAIProvider.AIGPROVIDERTYPE_Ollama);
        document("AIG_Provider", provider.get_ID(), AIDatasets.PROVIDER_DOCUMENT, ProviderSettings.SCHEMA_URI,
            "{\"maxTokens\":2048}");
        AIDatasets.reset();
        assertThat(asSystem(() -> ProviderSettings.of(provider).maxTokens())).as("a tenant provider, read on a System thread")
            .isEqualTo(2048);
        assertThat(Env.getAD_Client_ID(Env.getCtx())).as("the thread's tenant is back").isEqualTo(clientId);
    }

    @Test
    void aSystemProviderTakesTheSystemDocumentNotTheTenants() {
        MAIProvider provider = asSystem(() -> {
            MAIProvider p = new MAIProvider(Env.getCtx(), 0, null);
            p.setName("CLD-3149 System provider");
            p.setAIGProviderType(MAIProvider.AIGPROVIDERTYPE_Ollama);
            p.setAD_User_ID(SUPER_USER);
            p.saveEx();
            cleanup.add(() -> asSystem(() -> p.delete(true)));
            Anchor anchor = Anchor.of(MAIProvider.Table_Name, p.get_ID(), null);
            Outcome outcome = Datasets.asSystem().document(anchor, AIDatasets.PROVIDER_DOCUMENT, null)
                .write(ProviderSettings.SCHEMA_URI, "{\"maxTokens\":3000}", 0, Caller.ADMIN);
            assertThat(outcome.isOk()).as(String.valueOf(outcome.getErrors())).isTrue();
            cleanup.add(() -> asSystem(
                () -> delete(Datasets.asSystem().document(anchor, AIDatasets.PROVIDER_DOCUMENT, null))));
            return p;
        });
        AIDatasets.reset();
        assertThat(provider.getAD_Client_ID()).isZero();
        assertThat(provider.getProviderSettings().maxTokens()).as("the System document, read from the tenant")
            .isEqualTo(3000);

        // a tenant's own document on the shared System provider is not read: the built model is shared
        document(MAIProvider.Table_Name, provider.get_ID(), AIDatasets.PROVIDER_DOCUMENT, ProviderSettings.SCHEMA_URI,
            "{\"maxTokens\":2000}");
        assertThat(provider.getProviderSettings().maxTokens()).isEqualTo(3000);
    }

    @Test
    void theRoleOverridesTheTenantAndAWrongValueIsRefused() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        int roleId = Env.getAD_Role_ID(Env.getCtx());
        assertThat(roleId).as("test role").isPositive();
        document("AD_Client", clientId, AIDatasets.SETTINGS_DOCUMENT, AISettings.SCHEMA_URI,
            "{\"queryMaxRows\":42,\"chatStreaming\":false}");
        document("AD_Role", roleId, AIDatasets.SETTINGS_DOCUMENT, AISettings.SCHEMA_URI,
            "{\"queryMaxRows\":7}");

        assertThat(AISettings.queryMaxRows(clientId)).isEqualTo(7);
        assertThat(AISettings.chatStreaming(clientId)).isFalse();
        assertThat(write("AD_Org", GARDEN_WORLD_HQ_ORG, AIDatasets.SETTINGS_DOCUMENT, AISettings.SCHEMA_URI,
            "{\"ragMaxResults\":0}").getRefusal()).as("0 is below the schema minimum: the dataset API refuses it")
            .contains(Outcome.Refusal.INVALID);
        assertThat(AISettings.ragMaxResults(clientId)).isEqualTo(AIDefaults.RAG_MAX_RESULTS);
        assertThat(AISettings.chatMemoryMessages(clientId)).isEqualTo(AIDefaults.CHAT_MEMORY_MESSAGES);
    }

    @Test
    void everyAiSettingIsReadFromTheTenantDocument() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        document("AD_Client", clientId, AIDatasets.SETTINGS_DOCUMENT, AISettings.SCHEMA_URI, """
            {"queryDatabaseEnabled":false,"queryMaxRows":11,"queryTimeoutSeconds":12,"queryMaxFailures":13,
             "readTableDefaultRows":14,"readTableMaxRows":15,"ragMinScore":0.55,"ragMaxResults":16,
             "chatMemoryMessages":17,"chatStreaming":false,
             "mcpServers":[{"name":"crm","transport":"http","url":"https://mcp.example.com"}],
             "mcpServerEnabled":false,"mcpMaxRequestBytes":2048,"mcpMaxEmbeddedKb":18}""");
        assertThat(AISettings.queryDatabaseEnabled(clientId)).isFalse();
        assertThat(AISettings.queryMaxRows(clientId)).isEqualTo(11);
        assertThat(AISettings.queryTimeoutSeconds(clientId)).isEqualTo(12);
        assertThat(AISettings.queryMaxFailures(clientId)).isEqualTo(13);
        assertThat(AISettings.readTableDefaultRows(clientId)).isEqualTo(14);
        assertThat(AISettings.readTableMaxRows(clientId)).isEqualTo(15);
        assertThat(AISettings.ragMinScore(clientId)).isEqualTo(0.55);
        assertThat(AISettings.ragMaxResults(clientId)).isEqualTo(16);
        assertThat(AISettings.chatMemoryMessages(clientId)).isEqualTo(17);
        assertThat(AISettings.chatStreaming(clientId)).isFalse();
        assertThat(AISettings.mcpServers(clientId)).contains("\"crm\"").startsWith("[");
        assertThat(AISettings.mcpServerEnabled(clientId)).isFalse();
        assertThat(AISettings.mcpMaxRequestBytes(clientId)).isEqualTo(2048);
        assertThat(AISettings.mcpMaxEmbeddedKb(clientId)).isEqualTo(18);
    }

    @Test
    void mcpServersCountOnlyOnTheTenant() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        assertThat(write("AD_Role", Env.getAD_Role_ID(Env.getCtx()), AIDatasets.SETTINGS_DOCUMENT, AISettings.SCHEMA_URI,
            "{\"mcpServers\":[{\"name\":\"x\",\"transport\":\"http\"}]}").getRefusal())
            .as("x-anchors AD_Client: the dataset API refuses it on a role").contains(Outcome.Refusal.INVALID);
        assertThat(AISettings.mcpServers(clientId)).isEmpty();
    }

    @Test
    void everyProviderSettingIsReadAndAChangeRebuildsTheModel() {
        MAIProvider provider = provider("CLD-3146 wiring provider", MAIProvider.AIGPROVIDERTYPE_Ollama);
        Object before = LangChain4jProviderFactory.buildStamp(provider);

        document("AIG_Provider", provider.getAIG_Provider_ID(), AIDatasets.PROVIDER_DOCUMENT,
            ProviderSettings.SCHEMA_URI, """
            {"thinking":"on","effort":"high","maxTokens":2000,"temperature":0.2,"embeddingModel":"emb-x",
             "region":"eu-west-1","timeoutSeconds":60,"logRequests":true}""");
        ProviderSettings s = provider.getProviderSettings();
        assertThat(s).isEqualTo(new ProviderSettings(ProviderSettings.THINKING_ON, "high", 2000, 0.2, "eu-west-1", 60,
            "emb-x", true));
        assertThat(s.thinkingBudget()).isEqualTo(8192);
        assertThat(LangChain4jProviderFactory.buildStamp(provider))
            .as("a settings change rebuilds the cached model").isNotEqualTo(before);
    }

    @Test
    void aProviderWithoutAModelBuildsNone() {
        // ADR-070: no built-in model, for any provider type
        for (String type : new String[] { MAIProvider.AIGPROVIDERTYPE_Ollama, MAIProvider.AIGPROVIDERTYPE_AWSBedrock,
                MAIProvider.AIGPROVIDERTYPE_AnthropicClaude }) {
            MAIProvider provider = new MAIProvider(Env.getCtx(), 0, getTrxName());
            provider.setName("CLD-3145 provider without model " + type);
            provider.setAIGProviderType(type);
            provider.setAD_User_ID(Env.getAD_User_ID(Env.getCtx()));
            provider.setAPIKey("key:secret:eu-central-1");
            provider.saveEx();
            assertThatThrownBy(() -> LangChain4jProviderFactory.create(provider)).as(type)
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Model Name");
            assertThatThrownBy(() -> LangChain4jProviderFactory.createStreaming(provider)).as(type)
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("Model Name");
            assertThatThrownBy(() -> LangChain4jProviderFactory.createEmbeddingModel(provider)).as(type)
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("embeddingModel");
        }
    }

    @Test
    void theModelComesFromTheProvider() {
        MAIProvider provider = provider("CLD-3145 provider with model", MAIProvider.AIGPROVIDERTYPE_Ollama);
        provider.setModelName("any-model-id");
        provider.saveEx();
        document("AIG_Provider", provider.getAIG_Provider_ID(), AIDatasets.PROVIDER_DOCUMENT,
            ProviderSettings.SCHEMA_URI, "{\"embeddingModel\":\"any-embedding-id\"}");
        assertThat(LangChain4jProviderFactory.create(provider)).isNotNull();
        assertThat(LangChain4jProviderFactory.createStreaming(provider)).isNotNull();
        assertThat(LangChain4jProviderFactory.createEmbeddingModel(provider)).isNotNull();
    }

    @Test
    void withoutDocumentsTheDefaultsApply() {
        int clientId = Env.getAD_Client_ID(Env.getCtx());
        assertThat(AISettings.queryMaxRows(clientId)).isEqualTo(AIDefaults.QUERY_MAX_ROWS);
        assertThat(AISettings.readTableMaxRows(clientId)).isEqualTo(AIDefaults.READTABLE_MAX_ROWS);
        assertThat(AISettings.ragMinScore(clientId)).isEqualTo(AIDefaults.RAG_MIN_SCORE);
        assertThat(AISettings.chatMemoryMessages(clientId)).isEqualTo(AIDefaults.CHAT_MEMORY_MESSAGES);
        assertThat(AISettings.chatStreaming(clientId)).isTrue();
        assertThat(AISettings.mcpServerEnabled(clientId)).isTrue();
    }
}
