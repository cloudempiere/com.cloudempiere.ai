-- CLD-3146: AI settings in one place (ADR-069)
-- Settings are AD_Dataset documents described by two JSON schemas: ai.provider on an AIG_Provider record
-- (schema ai/provider-settings) and ai.settings on an AD_Role, AD_Org or AD_Client record (schema ai/settings).
-- The schemas are com.cloudempiere.ai.core/schema/*.v1.schema.json, minified (ProviderSettingsTest checks it).
-- No document is needed: unset keys take the schema default. Labels and group titles are AD_Message AIG_Setting*.
-- ThinkingBudgetTokens (CLD-3137) is removed: a set budget becomes thinking and effort in ai.provider.
-- The script can run again: every insert checks first, the column is dropped only while it exists.
-- An AIG_MCP_SERVERS value that starts with [ but is not JSON stops the move: correct the entry and run it again.
SET SQLBLANKLINES ON
SET DEFINE OFF

SELECT register_migration_script('202612121600_CLD-3146.sql') FROM dual
;

-- JSON Schema ai/provider-settings 1.0.0
INSERT INTO AD_JsonSchema (AD_JsonSchema_ID,AD_JsonSchema_UU,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,Name,Description,EntityType,JsonSchemaVersion,JsonSchemaURI,IsJsonSchemaPublished,IsJsonSchemaDeprecated,jsondata)
SELECT 800005,'c53a8e7b-dc25-43da-bd8b-3b36e880662d',0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),100,TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),100,'ai/provider-settings','AI provider settings','Model settings of an AI provider (AD_Dataset ai.provider on its AIG_Provider record): thinking, effort, answer length, temperature, AWS region, timeout, embedding model, request logging','MM02','1.0.0','https://schemas.cloudempiere.com/ai/provider-settings/1.0.0','Y','N',
  TO_CLOB('{"$schema":"https://json-schema.org/draft/2020-12/schema","$id":"https://schemas.cloudempiere.com/ai/provider-settings/1.0.0","title":"AI provider settings","description":"Model settings of one AI provider (AD_Dataset document ai.provider on its AIG_Provider record). Every key is optional: an empty value uses the default. Groups: Model (what the model does), AWS Bedrock (the AWS connection), Local behaviour (how this server calls the model).","$comment":"CLD-3146, ADR-069. Read through com.cloudempiere.ai.settings.AIDatasets (only documents owned by the provider''s tenant) and ProviderSettings; defaults in AIDefaults; list in docs/reference/SETTINGS.md. Registered as AD_JsonSchema ai/provider-settings 1.0.0; keep the migration 202612121600_CLD-3146 in step (ProviderSettingsTest).","type":"object","additionalProperties":false,"x-anchors":["AIG_Provider"],"properties":{"thinking":{"type":"string","oneOf":[{"const":"off","title":"Off"},{"const":"on","title":"On"}],"default":"off","title":"Thinking","x-label":"AIG_Setting_Thinking","x-field-group":"AIG_SettingGroup_Model","description":"On: the model thinks before it answers, and the chat shows the thinking in the timeline. Only the streaming chat uses it, with Anthropic and AWS Bedrock (Claude). Thinking is billed as output and the answer starts later. Default: off.","propertyOrder":10},"effort":{"type":"string","oneOf":[{"const":"low","title":"Low"},{"const":"medium","title":"Medium"},{"const":"high","title":"High"},{"const":"xhigh","title":"Extra high"},{"const":"max","title":"Maximum"}],"title":"Effort","x-label":"AIG_Setting_Effort","description":"How much the model thinks and works on an answer: low for short lookups, high for analysis. Higher effort costs more and takes longer. Empty: the model''s default.","$comment":"Until CLD-3145 it sets the thinking budget: low 2048, medium 4096, high 8192, xhigh 16384, max 32768 tokens; none 4096.","propertyOrder":20},"maxTokens":{"type":"integer","minimum":1024,"maximum":128000,"default":4096,"title":"Answer length (tokens)","x-label":"AIG_Setting_MaxTokens","description":"The longest answer in tokens (about 0.75 words each). With thinking on, the thinking comes on top. Default: 4096.","propertyOrder":30},"temperature":{"type":"number","minimum":0,"maximum":1,"default":0.7,"title":"Temperature","x-label":"AIG_Setting_Temperature","description":"Randomness of the answer, 0 to 1: lower is more predictable. Used only by models that accept it; with thinking on it is 1. Default: 0.7.","$comment":"CLD-3145 stops sending it to current Claude models, which refuse it.","propertyOrder":40},"embeddingModel":{"type":"string","minLength":1,"title":"Embedding model","x-label":"AIG_Setting_EmbeddingModel","description":"Model that turns text into vectors for the knowledge search (RAG). It must give 1024 dimensions. Default: amazon.titan-embed-text-v2:0 (AWS Bedrock and Anthropic), text-embedding-3-small (AI Hub), nomic-embed-text (Ollama).","$comment":"Only the System p')
  || TO_CLOB('rovider''s embedding model fills AIG_Embedding (ADR-066); vector(1024).","propertyOrder":50},"region":{"type":"string","pattern":"^[a-z]{2}(-[a-z]+)+-[0-9]+$","title":"AWS region","x-label":"AIG_Setting_Region","x-field-group":"AIG_SettingGroup_AWS","description":"AWS Bedrock region, e.g. eu-central-1. Overrides a region at the end of the API key (accessKeyId:secretAccessKey:region). Default: the region in the API key, else us-east-1.","examples":["eu-central-1","us-east-1"],"propertyOrder":60},"timeoutSeconds":{"type":"integer","minimum":10,"maximum":900,"default":300,"title":"Timeout (seconds)","x-label":"AIG_Setting_TimeoutSeconds","x-field-group":"AIG_SettingGroup_Local","description":"How long this server waits for the model''s answer before it gives up. Raise it for long answers with thinking. Default: 300.","propertyOrder":70},"logRequests":{"type":"boolean","default":false,"title":"Log requests","x-label":"AIG_Setting_LogRequests","description":"Writes each request and answer, prompts and ERP data included, to the server log. For troubleshooting only; turn it off again. Default: off.","propertyOrder":80}}}')
FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_JsonSchema WHERE JsonSchemaURI='https://schemas.cloudempiere.com/ai/provider-settings/1.0.0')
;

-- JSON Schema ai/settings 1.0.0
INSERT INTO AD_JsonSchema (AD_JsonSchema_ID,AD_JsonSchema_UU,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,Name,Description,EntityType,JsonSchemaVersion,JsonSchemaURI,IsJsonSchemaPublished,IsJsonSchemaDeprecated,jsondata)
SELECT 800007,'4f0e7f2c-2b8e-4c43-9d0a-6a1b0f3e5c71',0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),100,TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),100,'ai/settings','AI settings','What the AI may do and how much, per role, organization or tenant (AD_Dataset ai.settings): data queries, knowledge search, chat, MCP','MM02','1.0.0','https://schemas.cloudempiere.com/ai/settings/1.0.0','Y','N',
  TO_CLOB('{"$schema":"https://json-schema.org/draft/2020-12/schema","$id":"https://schemas.cloudempiere.com/ai/settings/1.0.0","title":"AI settings","description":"What the AI assistant may do and how much, per role, organization or tenant (AD_Dataset document ai.settings). The most specific anchor that sets a key wins: role, then organization, then tenant; otherwise the default here applies to everyone.","$comment":"CLD-3146, ADR-069. Read by com.cloudempiere.ai.settings.AISettings; only documents owned by the login tenant are read. Defaults must equal AIDefaults (ProviderSettingsTest). Registered as AD_JsonSchema ai/settings 1.0.0; keep migration 202612121600_CLD-3146 in step.","type":"object","additionalProperties":false,"x-anchors":["AD_Role","AD_Org","AD_Client"],"properties":{"queryDatabaseEnabled":{"type":"boolean","default":true,"title":"Free SQL","x-label":"AIG_Setting_QueryDatabaseEnabled","x-field-group":"AIG_SettingGroup_Queries","description":"Lets the AI write its own SQL (queryDatabase, searchRecords) for sums, counts and grouping. Off: the AI reads data only through readTable. Was System Configurator AIG_QUERY_DATABASE_ENABLED. Default: on.","propertyOrder":10},"queryMaxRows":{"type":"integer","minimum":1,"maximum":10000,"default":100,"title":"Rows per query","x-label":"AIG_Setting_QueryMaxRows","description":"Most rows one free SQL query or a chart context returns to the AI. Default: 100.","propertyOrder":20},"queryTimeoutSeconds":{"type":"integer","minimum":1,"maximum":300,"default":5,"title":"Query timeout (seconds)","x-label":"AIG_Setting_QueryTimeoutSeconds","description":"How long one database query of the AI may run before it is stopped. Default: 5.","propertyOrder":30},"queryMaxFailures":{"type":"integer","minimum":1,"maximum":50,"default":6,"title":"Failed queries before stop","x-label":"AIG_Setting_QueryMaxFailures","description":"Failed data tool calls in a row before the AI stops and tells the user. Default: 6.","propertyOrder":40},"readTableDefaultRows":{"type":"integer","minimum":1,"maximum":10000,"default":50,"title":"readTable rows","x-label":"AIG_Setting_ReadTableDefaultRows","description":"Rows the readTable tool returns when the AI asks for no number. Default: 50.","propertyOrder":50},"readTableMaxRows":{"type":"integer","minimum":1,"maximum":10000,"default":500,"title":"readTable row limit","x-label":"AIG_Setting_ReadTableMaxRows","description":"Most rows of one readTable call, whatever the AI asks for. Default: 500.","propertyOrder":60},"ragMinScore":{"type":"number","minimum":0,"maximum":1,"default":0.7,"title":"Lowest match score","x-label":"AIG_Setting_RagMinScore","x-field-group":"AIG_SettingGroup_Knowledge","description":"How similar (0 to 1) a knowledge text must be to the question to be used. Lower finds more, but less relevant texts. Default: 0.7.","propertyOrder":70},"ragMaxResults":{"type":"integer","minimum":1,"maximum":50,"default":5,"title":"Knowledge hits","x-label":"AIG_Setting_RagMaxResults","description')
  || TO_CLOB('":"Knowledge texts one search gives the AI. More gives more context and costs more tokens. Default: 5.","propertyOrder":80},"chatMemoryMessages":{"type":"integer","minimum":2,"maximum":200,"default":20,"title":"Conversation memory (messages)","x-label":"AIG_Setting_ChatMemoryMessages","x-field-group":"AIG_SettingGroup_Chat","description":"Messages of a conversation the AI sees with each question. More remembers more and costs more tokens. Default: 20.","propertyOrder":90},"chatStreaming":{"type":"boolean","default":true,"title":"Show the answer while it is written","x-label":"AIG_Setting_ChatStreaming","description":"On: the chat shows the answer and the tool steps as they arrive. Off: the answer appears when it is complete. Default: on.","propertyOrder":100},"mcpServers":{"type":"array","default":[],"title":"External MCP servers","x-label":"AIG_Setting_McpServers","x-field-group":"AIG_SettingGroup_Mcp","x-anchors":["AD_Client"],"description":"External MCP servers whose tools the AI may use, with name, transport (stdio or http), command or url, and roles (ADR-049). Tenant only: which roles may use a server is its roles list. Was System Configurator AIG_MCP_SERVERS. Default: none.","items":{"type":"object"},"$comment":"Entries are checked one by one when the servers are connected (MCPToolProviderFactory.parseServerConfigs): a wrong entry is skipped with a warning, the others still work.","propertyOrder":110},"mcpServerEnabled":{"type":"boolean","default":true,"title":"MCP endpoint /ai-mcp","x-label":"AIG_Setting_McpServerEnabled","description":"On: outside MCP clients (with a valid token and a role with AI access) may use this AI''s tools through /ai-mcp. Default: on.","propertyOrder":120},"mcpMaxRequestBytes":{"type":"integer","minimum":1,"maximum":104857600,"default":1048576,"title":"Largest MCP request (bytes)","x-label":"AIG_Setting_McpMaxRequestBytes","description":"Largest request /ai-mcp accepts. Was System Configurator AI_MCP_MAX_REQUEST_BYTES. Default: 1048576 (1 MB).","propertyOrder":130},"mcpMaxEmbeddedKb":{"type":"integer","minimum":1,"maximum":102400,"default":2048,"title":"Largest inline file (KB)","x-label":"AIG_Setting_McpMaxEmbeddedKb","description":"Largest file /ai-mcp returns inside the answer; larger files are only linked. Was System Configurator AI_MCP_MAX_EMBEDDED_KB. Default: 2048.","propertyOrder":140}}}')
FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_JsonSchema WHERE JsonSchemaURI='https://schemas.cloudempiere.com/ai/settings/1.0.0')
;

-- Carry a set Thinking Budget Tokens (CLD-3137) over into the provider settings document ai.provider, with the
-- effort that gives the same budget (AIDefaults.THINKING_BUDGET_BY_EFFORT); a provider that has the document keeps it.
-- Then the column goes. Both only while the column exists, so the script can run again.
DECLARE
  n NUMBER;
BEGIN
  SELECT COUNT(*) INTO n FROM USER_TAB_COLUMNS WHERE TABLE_NAME='AIG_PROVIDER' AND COLUMN_NAME='THINKINGBUDGETTOKENS';
  IF n>0 THEN
    EXECUTE IMMEDIATE q'[INSERT INTO AD_Dataset (AD_Dataset_ID,AD_Dataset_UU,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,Name,AD_Table_ID,Record_ID,AD_JsonSchema_ID,DatasetType,Revision,jsondata)
      SELECT nextidfunc((SELECT AD_Sequence_ID FROM AD_Sequence WHERE Name='AD_Dataset' AND IsTableID='Y' AND AD_Client_ID=0),'N'),generate_uuid(),p.AD_Client_ID,0,'Y',SYSDATE,100,SYSDATE,100,'ai.provider','ai.provider',(SELECT AD_Table_ID FROM AD_Table WHERE TableName='AIG_Provider'),p.AIG_Provider_ID,(SELECT AD_JsonSchema_ID FROM AD_JsonSchema WHERE JsonSchemaURI='https://schemas.cloudempiere.com/ai/provider-settings/1.0.0'),'D',1,'{"thinking":"on","effort":"' || CASE WHEN p.ThinkingBudgetTokens<=2048 THEN 'low' WHEN p.ThinkingBudgetTokens<=4096 THEN 'medium' WHEN p.ThinkingBudgetTokens<=8192 THEN 'high' WHEN p.ThinkingBudgetTokens<=16384 THEN 'xhigh' ELSE 'max' END || '"}'
      FROM AIG_Provider p WHERE p.ThinkingBudgetTokens>0 AND NOT EXISTS (SELECT 1 FROM AD_Dataset d WHERE d.Value='ai.provider'
        AND d.Record_ID=p.AIG_Provider_ID AND d.AD_Table_ID=(SELECT AD_Table_ID FROM AD_Table WHERE TableName='AIG_Provider'))]';
    EXECUTE IMMEDIATE 'ALTER TABLE AIG_Provider DROP COLUMN ThinkingBudgetTokens';
  END IF;
END;
/

-- Remove the Thinking Budget Tokens dictionary entries (field 803941, column 805674, element 801336)
DELETE FROM AD_Field_Trl WHERE AD_Field_ID=803941
;

DELETE FROM AD_Field WHERE AD_Field_ID=803941
;

DELETE FROM AD_Column_Trl WHERE AD_Column_ID=805674
;

DELETE FROM AD_Column WHERE AD_Column_ID=805674
;

DELETE FROM AD_Element_Trl WHERE AD_Element_ID=801336
;

DELETE FROM AD_Element WHERE AD_Element_ID=801336
;

-- Labels of the schema keys (x-label)
INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801280,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_Thinking','Thinking','On: the model thinks before it answers, and the chat shows the thinking in the timeline. Only the streaming chat uses it, with Anthropic and AWS Bedrock (Claude). Thinking is billed as output and the answer starts later. Default: off.','I','MM02','c60b2f61-607d-4154-a64d-0f377e222e5d' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801280 OR Value='AIG_Setting_Thinking')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801280,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Premýšľanie','On: the model thinks before it answers, and the chat shows the thinking in the timeline. Only the streaming chat uses it, with Anthropic and AWS Bedrock (Claude). Thinking is billed as output and the answer starts later. Default: off.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801280 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801280,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Přemýšlení','On: the model thinks before it answers, and the chat shows the thinking in the timeline. Only the streaming chat uses it, with Anthropic and AWS Bedrock (Claude). Thinking is billed as output and the answer starts later. Default: off.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801280 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801280,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Gondolkodás','On: the model thinks before it answers, and the chat shows the thinking in the timeline. Only the streaming chat uses it, with Anthropic and AWS Bedrock (Claude). Thinking is billed as output and the answer starts later. Default: off.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801280 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801280,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Razonamiento','On: the model thinks before it answers, and the chat shows the thinking in the timeline. Only the streaming chat uses it, with Anthropic and AWS Bedrock (Claude). Thinking is billed as output and the answer starts later. Default: off.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801280 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801280 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801281,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_Effort','Effort','How much the model thinks and works on an answer: low for short lookups, high for analysis. Higher effort costs more and takes longer. Empty: the model''s default.','I','MM02','5f1c08ee-bc58-41ff-bf16-387b64ac0088' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801281 OR Value='AIG_Setting_Effort')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801281,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Úsilie','How much the model thinks and works on an answer: low for short lookups, high for analysis. Higher effort costs more and takes longer. Empty: the model''s default.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801281 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801281,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Úsilí','How much the model thinks and works on an answer: low for short lookups, high for analysis. Higher effort costs more and takes longer. Empty: the model''s default.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801281 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801281,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Erőfeszítés','How much the model thinks and works on an answer: low for short lookups, high for analysis. Higher effort costs more and takes longer. Empty: the model''s default.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801281 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801281,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Esfuerzo','How much the model thinks and works on an answer: low for short lookups, high for analysis. Higher effort costs more and takes longer. Empty: the model''s default.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801281 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801281 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801282,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_MaxTokens','Answer length (tokens)','The longest answer in tokens (about 0.75 words each). With thinking on, the thinking comes on top. Default: 4096.','I','MM02','35e135aa-b024-490b-814a-56693d82d795' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801282 OR Value='AIG_Setting_MaxTokens')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801282,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Dĺžka odpovede (tokeny)','The longest answer in tokens (about 0.75 words each). With thinking on, the thinking comes on top. Default: 4096.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801282 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801282,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Délka odpovědi (tokeny)','The longest answer in tokens (about 0.75 words each). With thinking on, the thinking comes on top. Default: 4096.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801282 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801282,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Válasz hossza (token)','The longest answer in tokens (about 0.75 words each). With thinking on, the thinking comes on top. Default: 4096.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801282 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801282,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Longitud de la respuesta (tokens)','The longest answer in tokens (about 0.75 words each). With thinking on, the thinking comes on top. Default: 4096.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801282 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801282 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801283,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_Temperature','Temperature','Randomness of the answer, 0 to 1: lower is more predictable. Used only by models that accept it; with thinking on it is 1. Default: 0.7.','I','MM02','5ff8ff48-0f41-45c4-89a4-baf0c33b292d' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801283 OR Value='AIG_Setting_Temperature')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801283,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Teplota','Randomness of the answer, 0 to 1: lower is more predictable. Used only by models that accept it; with thinking on it is 1. Default: 0.7.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801283 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801283,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Teplota','Randomness of the answer, 0 to 1: lower is more predictable. Used only by models that accept it; with thinking on it is 1. Default: 0.7.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801283 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801283,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Hőmérséklet','Randomness of the answer, 0 to 1: lower is more predictable. Used only by models that accept it; with thinking on it is 1. Default: 0.7.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801283 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801283,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Temperatura','Randomness of the answer, 0 to 1: lower is more predictable. Used only by models that accept it; with thinking on it is 1. Default: 0.7.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801283 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801283 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801284,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_Region','AWS region','AWS Bedrock region, e.g. eu-central-1. Overrides a region at the end of the API key (accessKeyId:secretAccessKey:region). Default: the region in the API key, else us-east-1.','I','MM02','a3219025-87fa-4254-9353-b9a85423a8e8' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801284 OR Value='AIG_Setting_Region')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801284,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Región AWS','AWS Bedrock region, e.g. eu-central-1. Overrides a region at the end of the API key (accessKeyId:secretAccessKey:region). Default: the region in the API key, else us-east-1.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801284 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801284,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Region AWS','AWS Bedrock region, e.g. eu-central-1. Overrides a region at the end of the API key (accessKeyId:secretAccessKey:region). Default: the region in the API key, else us-east-1.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801284 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801284,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'AWS régió','AWS Bedrock region, e.g. eu-central-1. Overrides a region at the end of the API key (accessKeyId:secretAccessKey:region). Default: the region in the API key, else us-east-1.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801284 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801284,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Región de AWS','AWS Bedrock region, e.g. eu-central-1. Overrides a region at the end of the API key (accessKeyId:secretAccessKey:region). Default: the region in the API key, else us-east-1.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801284 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801284 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801285,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_TimeoutSeconds','Timeout (seconds)','How long this server waits for the model''s answer before it gives up. Raise it for long answers with thinking. Default: 300.','I','MM02','701397c8-a369-4c80-bbe8-e62e3606de1b' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801285 OR Value='AIG_Setting_TimeoutSeconds')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801285,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Časový limit (sekundy)','How long this server waits for the model''s answer before it gives up. Raise it for long answers with thinking. Default: 300.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801285 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801285,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Časový limit (sekundy)','How long this server waits for the model''s answer before it gives up. Raise it for long answers with thinking. Default: 300.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801285 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801285,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Időkorlát (másodperc)','How long this server waits for the model''s answer before it gives up. Raise it for long answers with thinking. Default: 300.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801285 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801285,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Tiempo de espera (segundos)','How long this server waits for the model''s answer before it gives up. Raise it for long answers with thinking. Default: 300.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801285 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801285 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801286,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_EmbeddingModel','Embedding model','Model that turns text into vectors for the knowledge search (RAG). It must give 1024 dimensions. Default: amazon.titan-embed-text-v2:0 (AWS Bedrock and Anthropic), text-embedding-3-small (AI Hub), nomic-embed-text (Ollama).','I','MM02','e04bac75-ddec-4986-9143-039c93caf9f3' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801286 OR Value='AIG_Setting_EmbeddingModel')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801286,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Model pre vektory','Model that turns text into vectors for the knowledge search (RAG). It must give 1024 dimensions. Default: amazon.titan-embed-text-v2:0 (AWS Bedrock and Anthropic), text-embedding-3-small (AI Hub), nomic-embed-text (Ollama).','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801286 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801286,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Model pro vektory','Model that turns text into vectors for the knowledge search (RAG). It must give 1024 dimensions. Default: amazon.titan-embed-text-v2:0 (AWS Bedrock and Anthropic), text-embedding-3-small (AI Hub), nomic-embed-text (Ollama).','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801286 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801286,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Vektorizáló modell','Model that turns text into vectors for the knowledge search (RAG). It must give 1024 dimensions. Default: amazon.titan-embed-text-v2:0 (AWS Bedrock and Anthropic), text-embedding-3-small (AI Hub), nomic-embed-text (Ollama).','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801286 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801286,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Modelo de embeddings','Model that turns text into vectors for the knowledge search (RAG). It must give 1024 dimensions. Default: amazon.titan-embed-text-v2:0 (AWS Bedrock and Anthropic), text-embedding-3-small (AI Hub), nomic-embed-text (Ollama).','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801286 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801286 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801287,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_LogRequests','Log requests','Writes each request and answer, prompts and ERP data included, to the server log. For troubleshooting only; turn it off again. Default: off.','I','MM02','fadafdfd-fd90-4ba1-abe2-cb92b94aca77' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801287 OR Value='AIG_Setting_LogRequests')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801287,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Zapisovať požiadavky do logu','Writes each request and answer, prompts and ERP data included, to the server log. For troubleshooting only; turn it off again. Default: off.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801287 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801287,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Zapisovat požadavky do logu','Writes each request and answer, prompts and ERP data included, to the server log. For troubleshooting only; turn it off again. Default: off.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801287 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801287,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Kérések naplózása','Writes each request and answer, prompts and ERP data included, to the server log. For troubleshooting only; turn it off again. Default: off.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801287 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801287,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Registrar solicitudes','Writes each request and answer, prompts and ERP data included, to the server log. For troubleshooting only; turn it off again. Default: off.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801287 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801287 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801309,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_QueryDatabaseEnabled','Free SQL','Lets the AI write its own SQL (queryDatabase, searchRecords) for sums, counts and grouping. Off: the AI reads data only through readTable. Was System Configurator AIG_QUERY_DATABASE_ENABLED. Default: on.','I','MM02','85a53466-e1d5-5b6d-8ee7-eb2dc944d533' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801309 OR Value='AIG_Setting_QueryDatabaseEnabled')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801309,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Voľné SQL','Lets the AI write its own SQL (queryDatabase, searchRecords) for sums, counts and grouping. Off: the AI reads data only through readTable. Was System Configurator AIG_QUERY_DATABASE_ENABLED. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801309 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801309,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Volné SQL','Lets the AI write its own SQL (queryDatabase, searchRecords) for sums, counts and grouping. Off: the AI reads data only through readTable. Was System Configurator AIG_QUERY_DATABASE_ENABLED. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801309 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801309,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Szabad SQL','Lets the AI write its own SQL (queryDatabase, searchRecords) for sums, counts and grouping. Off: the AI reads data only through readTable. Was System Configurator AIG_QUERY_DATABASE_ENABLED. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801309 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801309,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'SQL libre','Lets the AI write its own SQL (queryDatabase, searchRecords) for sums, counts and grouping. Off: the AI reads data only through readTable. Was System Configurator AIG_QUERY_DATABASE_ENABLED. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801309 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801309 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801310,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_QueryMaxRows','Rows per query','Most rows one free SQL query or a chart context returns to the AI. Default: 100.','I','MM02','99a5a41a-ee7c-543d-b33d-1c0e86d54925' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801310 OR Value='AIG_Setting_QueryMaxRows')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801310,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Riadky na dopyt','Most rows one free SQL query or a chart context returns to the AI. Default: 100.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801310 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801310,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Řádky na dotaz','Most rows one free SQL query or a chart context returns to the AI. Default: 100.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801310 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801310,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Sorok lekérdezésenként','Most rows one free SQL query or a chart context returns to the AI. Default: 100.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801310 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801310,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Filas por consulta','Most rows one free SQL query or a chart context returns to the AI. Default: 100.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801310 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801310 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801311,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_QueryTimeoutSeconds','Query timeout (seconds)','How long one database query of the AI may run before it is stopped. Default: 5.','I','MM02','af6da899-5fd1-5406-a5f7-ec2db2ac051c' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801311 OR Value='AIG_Setting_QueryTimeoutSeconds')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801311,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Časový limit dopytu (sekundy)','How long one database query of the AI may run before it is stopped. Default: 5.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801311 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801311,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Časový limit dotazu (sekundy)','How long one database query of the AI may run before it is stopped. Default: 5.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801311 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801311,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Lekérdezés időkorlátja (másodperc)','How long one database query of the AI may run before it is stopped. Default: 5.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801311 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801311,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Tiempo máximo de consulta (segundos)','How long one database query of the AI may run before it is stopped. Default: 5.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801311 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801311 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801312,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_QueryMaxFailures','Failed queries before stop','Failed data tool calls in a row before the AI stops and tells the user. Default: 6.','I','MM02','4e276bfc-b504-5a15-aed0-4bfe78435471' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801312 OR Value='AIG_Setting_QueryMaxFailures')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801312,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Neúspešné dopyty pred zastavením','Failed data tool calls in a row before the AI stops and tells the user. Default: 6.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801312 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801312,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Neúspěšné dotazy před zastavením','Failed data tool calls in a row before the AI stops and tells the user. Default: 6.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801312 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801312,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Sikertelen lekérdezések leállás előtt','Failed data tool calls in a row before the AI stops and tells the user. Default: 6.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801312 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801312,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Consultas fallidas antes de detenerse','Failed data tool calls in a row before the AI stops and tells the user. Default: 6.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801312 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801312 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801313,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_ReadTableDefaultRows','readTable rows','Rows the readTable tool returns when the AI asks for no number. Default: 50.','I','MM02','e2c77ff1-8d64-51eb-b4a4-b56df85c0027' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801313 OR Value='AIG_Setting_ReadTableDefaultRows')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801313,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Riadky readTable','Rows the readTable tool returns when the AI asks for no number. Default: 50.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801313 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801313,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Řádky readTable','Rows the readTable tool returns when the AI asks for no number. Default: 50.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801313 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801313,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'readTable sorok','Rows the readTable tool returns when the AI asks for no number. Default: 50.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801313 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801313,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Filas de readTable','Rows the readTable tool returns when the AI asks for no number. Default: 50.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801313 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801313 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801314,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_ReadTableMaxRows','readTable row limit','Most rows of one readTable call, whatever the AI asks for. Default: 500.','I','MM02','0062093e-2204-5613-9b7d-718e3d0e1a53' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801314 OR Value='AIG_Setting_ReadTableMaxRows')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801314,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Limit riadkov readTable','Most rows of one readTable call, whatever the AI asks for. Default: 500.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801314 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801314,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Limit řádků readTable','Most rows of one readTable call, whatever the AI asks for. Default: 500.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801314 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801314,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'readTable sorkorlát','Most rows of one readTable call, whatever the AI asks for. Default: 500.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801314 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801314,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Límite de filas de readTable','Most rows of one readTable call, whatever the AI asks for. Default: 500.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801314 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801314 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801315,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_RagMinScore','Lowest match score','How similar (0 to 1) a knowledge text must be to the question to be used. Lower finds more, but less relevant texts. Default: 0.7.','I','MM02','a1ac3711-80ae-53e0-ab10-677f06037204' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801315 OR Value='AIG_Setting_RagMinScore')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801315,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Najnižšia zhoda','How similar (0 to 1) a knowledge text must be to the question to be used. Lower finds more, but less relevant texts. Default: 0.7.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801315 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801315,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Nejnižší shoda','How similar (0 to 1) a knowledge text must be to the question to be used. Lower finds more, but less relevant texts. Default: 0.7.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801315 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801315,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Legkisebb egyezés','How similar (0 to 1) a knowledge text must be to the question to be used. Lower finds more, but less relevant texts. Default: 0.7.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801315 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801315,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Puntuación mínima','How similar (0 to 1) a knowledge text must be to the question to be used. Lower finds more, but less relevant texts. Default: 0.7.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801315 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801315 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801316,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_RagMaxResults','Knowledge hits','Knowledge texts one search gives the AI. More gives more context and costs more tokens. Default: 5.','I','MM02','228c736b-2b54-5ee9-987b-0248aaeb1fed' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801316 OR Value='AIG_Setting_RagMaxResults')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801316,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Nájdené texty','Knowledge texts one search gives the AI. More gives more context and costs more tokens. Default: 5.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801316 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801316,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Nalezené texty','Knowledge texts one search gives the AI. More gives more context and costs more tokens. Default: 5.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801316 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801316,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Találatok','Knowledge texts one search gives the AI. More gives more context and costs more tokens. Default: 5.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801316 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801316,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Resultados de conocimiento','Knowledge texts one search gives the AI. More gives more context and costs more tokens. Default: 5.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801316 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801316 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801317,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_ChatMemoryMessages','Conversation memory (messages)','Messages of a conversation the AI sees with each question. More remembers more and costs more tokens. Default: 20.','I','MM02','983bd385-30fb-5891-afa8-00e203353816' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801317 OR Value='AIG_Setting_ChatMemoryMessages')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801317,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Pamäť konverzácie (správy)','Messages of a conversation the AI sees with each question. More remembers more and costs more tokens. Default: 20.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801317 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801317,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Paměť konverzace (zprávy)','Messages of a conversation the AI sees with each question. More remembers more and costs more tokens. Default: 20.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801317 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801317,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Beszélgetés memóriája (üzenetek)','Messages of a conversation the AI sees with each question. More remembers more and costs more tokens. Default: 20.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801317 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801317,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Memoria de la conversación (mensajes)','Messages of a conversation the AI sees with each question. More remembers more and costs more tokens. Default: 20.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801317 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801317 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801318,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_ChatStreaming','Show the answer while it is written','On: the chat shows the answer and the tool steps as they arrive. Off: the answer appears when it is complete. Default: on.','I','MM02','b5b1e5d5-d98b-552b-9158-976b1004f987' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801318 OR Value='AIG_Setting_ChatStreaming')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801318,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Zobrazovať odpoveď počas písania','On: the chat shows the answer and the tool steps as they arrive. Off: the answer appears when it is complete. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801318 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801318,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Zobrazovat odpověď během psaní','On: the chat shows the answer and the tool steps as they arrive. Off: the answer appears when it is complete. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801318 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801318,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Válasz megjelenítése írás közben','On: the chat shows the answer and the tool steps as they arrive. Off: the answer appears when it is complete. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801318 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801318,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Mostrar la respuesta mientras se escribe','On: the chat shows the answer and the tool steps as they arrive. Off: the answer appears when it is complete. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801318 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801318 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801319,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_McpServers','External MCP servers','External MCP servers whose tools the AI may use, with name, transport (stdio or http), command or url, and roles (ADR-049). Tenant only: which roles may use a server is its roles list. Was System Configurator AIG_MCP_SERVERS. Default: none.','I','MM02','67fd9fa6-5a4a-5608-b0a4-b236f921a2f1' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801319 OR Value='AIG_Setting_McpServers')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801319,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Externé MCP servery','External MCP servers whose tools the AI may use, with name, transport (stdio or http), command or url, and roles (ADR-049). Tenant only: which roles may use a server is its roles list. Was System Configurator AIG_MCP_SERVERS. Default: none.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801319 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801319,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Externí MCP servery','External MCP servers whose tools the AI may use, with name, transport (stdio or http), command or url, and roles (ADR-049). Tenant only: which roles may use a server is its roles list. Was System Configurator AIG_MCP_SERVERS. Default: none.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801319 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801319,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Külső MCP szerverek','External MCP servers whose tools the AI may use, with name, transport (stdio or http), command or url, and roles (ADR-049). Tenant only: which roles may use a server is its roles list. Was System Configurator AIG_MCP_SERVERS. Default: none.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801319 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801319,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Servidores MCP externos','External MCP servers whose tools the AI may use, with name, transport (stdio or http), command or url, and roles (ADR-049). Tenant only: which roles may use a server is its roles list. Was System Configurator AIG_MCP_SERVERS. Default: none.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801319 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801319 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801320,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_McpServerEnabled','MCP endpoint /ai-mcp','On: outside MCP clients (with a valid token and a role with AI access) may use this AI''s tools through /ai-mcp. Default: on.','I','MM02','02810190-e15d-5d34-9099-d35848aaade0' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801320 OR Value='AIG_Setting_McpServerEnabled')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801320,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'MCP endpoint /ai-mcp','On: outside MCP clients (with a valid token and a role with AI access) may use this AI''s tools through /ai-mcp. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801320 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801320,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'MCP endpoint /ai-mcp','On: outside MCP clients (with a valid token and a role with AI access) may use this AI''s tools through /ai-mcp. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801320 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801320,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'MCP végpont /ai-mcp','On: outside MCP clients (with a valid token and a role with AI access) may use this AI''s tools through /ai-mcp. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801320 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801320,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Endpoint MCP /ai-mcp','On: outside MCP clients (with a valid token and a role with AI access) may use this AI''s tools through /ai-mcp. Default: on.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801320 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801320 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801321,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_McpMaxRequestBytes','Largest MCP request (bytes)','Largest request /ai-mcp accepts. Was System Configurator AI_MCP_MAX_REQUEST_BYTES. Default: 1048576 (1 MB).','I','MM02','106d855a-f3b3-5adf-affa-afd9f85a2120' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801321 OR Value='AIG_Setting_McpMaxRequestBytes')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801321,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Najväčšia MCP požiadavka (bajty)','Largest request /ai-mcp accepts. Was System Configurator AI_MCP_MAX_REQUEST_BYTES. Default: 1048576 (1 MB).','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801321 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801321,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Největší MCP požadavek (bajty)','Largest request /ai-mcp accepts. Was System Configurator AI_MCP_MAX_REQUEST_BYTES. Default: 1048576 (1 MB).','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801321 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801321,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Legnagyobb MCP kérés (bájt)','Largest request /ai-mcp accepts. Was System Configurator AI_MCP_MAX_REQUEST_BYTES. Default: 1048576 (1 MB).','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801321 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801321,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Solicitud MCP máxima (bytes)','Largest request /ai-mcp accepts. Was System Configurator AI_MCP_MAX_REQUEST_BYTES. Default: 1048576 (1 MB).','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801321 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801321 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801322,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_Setting_McpMaxEmbeddedKb','Largest inline file (KB)','Largest file /ai-mcp returns inside the answer; larger files are only linked. Was System Configurator AI_MCP_MAX_EMBEDDED_KB. Default: 2048.','I','MM02','fda17ae0-43e7-5aa4-861d-6766e86747d9' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801322 OR Value='AIG_Setting_McpMaxEmbeddedKb')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801322,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Najväčší vložený súbor (KB)','Largest file /ai-mcp returns inside the answer; larger files are only linked. Was System Configurator AI_MCP_MAX_EMBEDDED_KB. Default: 2048.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801322 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801322,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Největší vložený soubor (KB)','Largest file /ai-mcp returns inside the answer; larger files are only linked. Was System Configurator AI_MCP_MAX_EMBEDDED_KB. Default: 2048.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801322 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801322,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Legnagyobb beágyazott fájl (KB)','Largest file /ai-mcp returns inside the answer; larger files are only linked. Was System Configurator AI_MCP_MAX_EMBEDDED_KB. Default: 2048.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801322 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801322,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Archivo incrustado máximo (KB)','Largest file /ai-mcp returns inside the answer; larger files are only linked. Was System Configurator AI_MCP_MAX_EMBEDDED_KB. Default: 2048.','N',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801322 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801322 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

-- Titles of the setting groups (x-field-group)
INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801288,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_SettingGroup_Model','Model',NULL,'I','MM02','691e1675-4955-4788-ba80-901d00f4190b' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801288 OR Value='AIG_SettingGroup_Model')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801288,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Model',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801288 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801288,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Model',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801288 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801288,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Modell',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801288 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801288,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Modelo',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801288 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801288 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801289,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_SettingGroup_AWS','AWS Bedrock',NULL,'I','MM02','7a5d2197-1dd5-40f1-a357-77a5311182e8' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801289 OR Value='AIG_SettingGroup_AWS')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801289,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'AWS Bedrock',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801289 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801289,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'AWS Bedrock',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801289 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801289,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'AWS Bedrock',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801289 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801289,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'AWS Bedrock',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801289 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801289 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801290,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_SettingGroup_Local','Local behaviour',NULL,'I','MM02','4e32be84-b63f-4629-a82a-f6f0eb19922f' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801290 OR Value='AIG_SettingGroup_Local')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801290,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Správanie servera',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801290 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801290,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Chování serveru',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801290 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801290,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Szerver működése',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801290 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801290,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Comportamiento del servidor',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801290 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801290 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801323,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_SettingGroup_Queries','Data queries',NULL,'I','MM02','0ece6f09-4b22-5bae-b1e0-33df295de807' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801323 OR Value='AIG_SettingGroup_Queries')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801323,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Dopyty na dáta',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801323 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801323,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Dotazy na data',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801323 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801323,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Adatlekérdezések',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801323 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801323,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Consultas de datos',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801323 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801323 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801324,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_SettingGroup_Knowledge','Knowledge search',NULL,'I','MM02','c3319089-6643-5c91-a96f-8a93fe94805f' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801324 OR Value='AIG_SettingGroup_Knowledge')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801324,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Vyhľadávanie znalostí',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801324 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801324,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Vyhledávání znalostí',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801324 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801324,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Tudáskeresés',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801324 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801324,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Búsqueda de conocimiento',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801324 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801324 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801325,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_SettingGroup_Chat','Chat',NULL,'I','MM02','1b4b0ce1-2f9c-597a-81f2-dc2d0bd8fda8' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801325 OR Value='AIG_SettingGroup_Chat')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801325,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Chat',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801325 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801325,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Chat',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801325 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801325,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Csevegés',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801325 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801325,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'Chat',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801325 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801325 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU) SELECT 801326,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'AIG_SettingGroup_Mcp','MCP',NULL,'I','MM02','c0f8593e-5298-5b19-b5d4-a2f1f84276f9' FROM dual WHERE NOT EXISTS (SELECT 1 FROM AD_Message WHERE AD_Message_ID=801326 OR Value='AIG_SettingGroup_Mcp')
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801326,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'MCP',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='sk_SK' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801326 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801326,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'MCP',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='cs_CZ' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801326 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801326,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'MCP',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='hu_HU' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801326 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT 801326,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,'MCP',NULL,'Y',generate_uuid() FROM AD_Language l WHERE l.AD_Language='es_CO' AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=801326 AND t.AD_Language=l.AD_Language)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU) SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,m.MsgText,m.MsgTip,'N',generate_uuid() FROM AD_Language l, AD_Message m WHERE m.AD_Message_ID=801326 AND l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;

-- Move the former System Configurator entries into AI settings documents (ai.settings on AD_Client): one document
-- per tenant, from its own entry or else the System entry; a System value equal to the default is not copied.
-- A tenant that already has an ai.settings document on its AD_Client record is left as it is.
-- Then the entries that were moved go: System entries, and tenant entries whose value is now in the document.
-- Entries the move skips stay, no longer read, for an administrator to move by hand: an organization entry, a value
-- that is not valid, a tenant entry of a tenant whose document existed before. A System entry applies only to the
-- tenants that exist now; a tenant created later starts from the defaults.
-- AI_MCP_ALLOWED_ORIGINS stays: the origin is checked before the tenant is known.
INSERT INTO AD_Dataset (AD_Dataset_ID,AD_Dataset_UU,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,Name,AD_Table_ID,Record_ID,AD_JsonSchema_ID,DatasetType,Revision,jsondata)
WITH legacy AS (SELECT s.AD_Client_ID,
    CASE s.Name WHEN 'AIG_QUERY_DATABASE_ENABLED' THEN 'queryDatabaseEnabled' WHEN 'AIG_MCP_SERVERS' THEN 'mcpServers'
      WHEN 'AI_MCP_MAX_REQUEST_BYTES' THEN 'mcpMaxRequestBytes' ELSE 'mcpMaxEmbeddedKb' END AS k,
    CASE WHEN s.Name='AIG_QUERY_DATABASE_ENABLED' THEN CASE WHEN UPPER(TRIM(s.Value)) IN ('Y','YES','TRUE') THEN 'true' ELSE 'false' END
      ELSE TRIM(s.Value) END AS v
  FROM AD_SysConfig s
  WHERE s.IsActive='Y' AND s.AD_Org_ID=0 AND (s.Name='AIG_QUERY_DATABASE_ENABLED'
    OR (s.Name IN ('AI_MCP_MAX_REQUEST_BYTES','AI_MCP_MAX_EMBEDDED_KB') AND REGEXP_LIKE(TRIM(s.Value), '^[0-9]+$') AND TRIM(s.Value)<>'0')
    OR (s.Name='AIG_MCP_SERVERS' AND TRIM(s.Value) LIKE '[%' AND TRIM(s.Value)<>'[]'))),
eff AS (SELECT c.AD_Client_ID, l.k, l.v FROM AD_Client c JOIN legacy l ON l.AD_Client_ID=c.AD_Client_ID
  UNION ALL SELECT c.AD_Client_ID, l.k, l.v FROM AD_Client c JOIN legacy l ON l.AD_Client_ID=0
  WHERE NOT EXISTS (SELECT 1 FROM legacy t WHERE t.AD_Client_ID=c.AD_Client_ID AND t.k=l.k)
  AND NOT ((l.k='queryDatabaseEnabled' AND l.v='true') OR (l.k='mcpMaxRequestBytes' AND l.v='1048576') OR (l.k='mcpMaxEmbeddedKb' AND l.v='2048'))),
doc AS (SELECT e.AD_Client_ID, JSON_OBJECTAGG(KEY e.k VALUE e.v FORMAT JSON RETURNING CLOB) AS jsondata FROM eff e JOIN AD_Client c ON c.AD_Client_ID=e.AD_Client_ID
  WHERE c.AD_Client_ID>0
  AND NOT EXISTS (SELECT 1 FROM AD_Dataset d WHERE d.Value='ai.settings' AND d.Record_ID=c.AD_Client_ID
    AND d.AD_Table_ID=(SELECT AD_Table_ID FROM AD_Table WHERE TableName='AD_Client'))
  GROUP BY e.AD_Client_ID)
SELECT nextidfunc((SELECT AD_Sequence_ID FROM AD_Sequence WHERE Name='AD_Dataset' AND IsTableID='Y' AND AD_Client_ID=0),'N'),generate_uuid(),doc.AD_Client_ID,0,'Y',SYSDATE,100,SYSDATE,100,'ai.settings','ai.settings',(SELECT AD_Table_ID FROM AD_Table WHERE TableName='AD_Client'),doc.AD_Client_ID,(SELECT AD_JsonSchema_ID FROM AD_JsonSchema WHERE JsonSchemaURI='https://schemas.cloudempiere.com/ai/settings/1.0.0'),'D',1,doc.jsondata
FROM doc
;

DELETE FROM AD_SysConfig s WHERE s.Name IN ('AIG_QUERY_DATABASE_ENABLED','AIG_MCP_SERVERS','AI_MCP_MAX_REQUEST_BYTES','AI_MCP_MAX_EMBEDDED_KB')
  AND s.IsActive='Y' AND s.AD_Org_ID=0 AND (s.Name='AIG_QUERY_DATABASE_ENABLED' OR (s.Name IN ('AI_MCP_MAX_REQUEST_BYTES','AI_MCP_MAX_EMBEDDED_KB') AND REGEXP_LIKE(TRIM(s.Value), '^[0-9]+$') AND TRIM(s.Value)<>'0') OR (s.Name='AIG_MCP_SERVERS' AND TRIM(s.Value) LIKE '[%' AND TRIM(s.Value)<>'[]'))
  AND (s.AD_Client_ID=0 OR EXISTS (SELECT 1 FROM AD_Dataset d WHERE d.Value='ai.settings' AND d.Record_ID=s.AD_Client_ID
    AND d.AD_Client_ID=s.AD_Client_ID AND d.AD_Table_ID=(SELECT AD_Table_ID FROM AD_Table WHERE TableName='AD_Client') AND ((s.Name='AIG_QUERY_DATABASE_ENABLED' AND JSON_EXISTS(d.jsondata, '$.queryDatabaseEnabled')) OR (s.Name='AIG_MCP_SERVERS' AND JSON_EXISTS(d.jsondata, '$.mcpServers')) OR (s.Name='AI_MCP_MAX_REQUEST_BYTES' AND JSON_EXISTS(d.jsondata, '$.mcpMaxRequestBytes')) OR (s.Name='AI_MCP_MAX_EMBEDDED_KB' AND JSON_EXISTS(d.jsondata, '$.mcpMaxEmbeddedKb')))))
;
