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

-- Labels of the schema keys (x-label) and titles of the setting groups (x-field-group): one AD_Message each, then
-- one translation per system language: sk_SK, cs_CZ, hu_HU and es_CO from the list, other languages a copy of the
-- English text. The help text (MsgTip) stays English, so label translations are marked not translated.
INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU)
SELECT v.id,0,0,'Y',TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 16:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),v.val,v.txt,v.tip,'I','MM02',v.uu FROM (SELECT 801280 AS id,'AIG_Setting_Thinking' AS val,'Thinking' AS txt,'On: the model thinks before it answers, and the chat shows the thinking in the timeline. Only the streaming chat uses it, with Anthropic and AWS Bedrock (Claude). Thinking is billed as output and the answer starts later. Default: off.' AS tip,'c60b2f61-607d-4154-a64d-0f377e222e5d' AS uu FROM dual
  UNION ALL SELECT 801281 AS id,'AIG_Setting_Effort' AS val,'Effort' AS txt,'How much the model thinks and works on an answer: low for short lookups, high for analysis. Higher effort costs more and takes longer. Empty: the model''s default.' AS tip,'5f1c08ee-bc58-41ff-bf16-387b64ac0088' AS uu FROM dual
  UNION ALL SELECT 801282 AS id,'AIG_Setting_MaxTokens' AS val,'Answer length (tokens)' AS txt,'The longest answer in tokens (about 0.75 words each). With thinking on, the thinking comes on top. Default: 4096.' AS tip,'35e135aa-b024-490b-814a-56693d82d795' AS uu FROM dual
  UNION ALL SELECT 801283 AS id,'AIG_Setting_Temperature' AS val,'Temperature' AS txt,'Randomness of the answer, 0 to 1: lower is more predictable. Used only by models that accept it; with thinking on it is 1. Default: 0.7.' AS tip,'5ff8ff48-0f41-45c4-89a4-baf0c33b292d' AS uu FROM dual
  UNION ALL SELECT 801284 AS id,'AIG_Setting_Region' AS val,'AWS region' AS txt,'AWS Bedrock region, e.g. eu-central-1. Overrides a region at the end of the API key (accessKeyId:secretAccessKey:region). Default: the region in the API key, else us-east-1.' AS tip,'a3219025-87fa-4254-9353-b9a85423a8e8' AS uu FROM dual
  UNION ALL SELECT 801285 AS id,'AIG_Setting_TimeoutSeconds' AS val,'Timeout (seconds)' AS txt,'How long this server waits for the model''s answer before it gives up. Raise it for long answers with thinking. Default: 300.' AS tip,'701397c8-a369-4c80-bbe8-e62e3606de1b' AS uu FROM dual
  UNION ALL SELECT 801286 AS id,'AIG_Setting_EmbeddingModel' AS val,'Embedding model' AS txt,'Model that turns text into vectors for the knowledge search (RAG). It must give 1024 dimensions. Default: amazon.titan-embed-text-v2:0 (AWS Bedrock and Anthropic), text-embedding-3-small (AI Hub), nomic-embed-text (Ollama).' AS tip,'e04bac75-ddec-4986-9143-039c93caf9f3' AS uu FROM dual
  UNION ALL SELECT 801287 AS id,'AIG_Setting_LogRequests' AS val,'Log requests' AS txt,'Writes each request and answer, prompts and ERP data included, to the server log. For troubleshooting only; turn it off again. Default: off.' AS tip,'fadafdfd-fd90-4ba1-abe2-cb92b94aca77' AS uu FROM dual
  UNION ALL SELECT 801309 AS id,'AIG_Setting_QueryDatabaseEnabled' AS val,'Free SQL' AS txt,'Lets the AI write its own SQL (queryDatabase, searchRecords) for sums, counts and grouping. Off: the AI reads data only through readTable. Was System Configurator AIG_QUERY_DATABASE_ENABLED. Default: on.' AS tip,'85a53466-e1d5-5b6d-8ee7-eb2dc944d533' AS uu FROM dual
  UNION ALL SELECT 801310 AS id,'AIG_Setting_QueryMaxRows' AS val,'Rows per query' AS txt,'Most rows one free SQL query or a chart context returns to the AI. Default: 100.' AS tip,'99a5a41a-ee7c-543d-b33d-1c0e86d54925' AS uu FROM dual
  UNION ALL SELECT 801311 AS id,'AIG_Setting_QueryTimeoutSeconds' AS val,'Query timeout (seconds)' AS txt,'How long one database query of the AI may run before it is stopped. Default: 5.' AS tip,'af6da899-5fd1-5406-a5f7-ec2db2ac051c' AS uu FROM dual
  UNION ALL SELECT 801312 AS id,'AIG_Setting_QueryMaxFailures' AS val,'Failed queries before stop' AS txt,'Failed data tool calls in a row before the AI stops and tells the user. Default: 6.' AS tip,'4e276bfc-b504-5a15-aed0-4bfe78435471' AS uu FROM dual
  UNION ALL SELECT 801313 AS id,'AIG_Setting_ReadTableDefaultRows' AS val,'readTable rows' AS txt,'Rows the readTable tool returns when the AI asks for no number. Default: 50.' AS tip,'e2c77ff1-8d64-51eb-b4a4-b56df85c0027' AS uu FROM dual
  UNION ALL SELECT 801314 AS id,'AIG_Setting_ReadTableMaxRows' AS val,'readTable row limit' AS txt,'Most rows of one readTable call, whatever the AI asks for. Default: 500.' AS tip,'0062093e-2204-5613-9b7d-718e3d0e1a53' AS uu FROM dual
  UNION ALL SELECT 801315 AS id,'AIG_Setting_RagMinScore' AS val,'Lowest match score' AS txt,'How similar (0 to 1) a knowledge text must be to the question to be used. Lower finds more, but less relevant texts. Default: 0.7.' AS tip,'a1ac3711-80ae-53e0-ab10-677f06037204' AS uu FROM dual
  UNION ALL SELECT 801316 AS id,'AIG_Setting_RagMaxResults' AS val,'Knowledge hits' AS txt,'Knowledge texts one search gives the AI. More gives more context and costs more tokens. Default: 5.' AS tip,'228c736b-2b54-5ee9-987b-0248aaeb1fed' AS uu FROM dual
  UNION ALL SELECT 801317 AS id,'AIG_Setting_ChatMemoryMessages' AS val,'Conversation memory (messages)' AS txt,'Messages of a conversation the AI sees with each question. More remembers more and costs more tokens. Default: 20.' AS tip,'983bd385-30fb-5891-afa8-00e203353816' AS uu FROM dual
  UNION ALL SELECT 801318 AS id,'AIG_Setting_ChatStreaming' AS val,'Show the answer while it is written' AS txt,'On: the chat shows the answer and the tool steps as they arrive. Off: the answer appears when it is complete. Default: on.' AS tip,'b5b1e5d5-d98b-552b-9158-976b1004f987' AS uu FROM dual
  UNION ALL SELECT 801319 AS id,'AIG_Setting_McpServers' AS val,'External MCP servers' AS txt,'External MCP servers whose tools the AI may use, with name, transport (stdio or http), command or url, and roles (ADR-049). Tenant only: which roles may use a server is its roles list. Was System Configurator AIG_MCP_SERVERS. Default: none.' AS tip,'67fd9fa6-5a4a-5608-b0a4-b236f921a2f1' AS uu FROM dual
  UNION ALL SELECT 801320 AS id,'AIG_Setting_McpServerEnabled' AS val,'MCP endpoint /ai-mcp' AS txt,'On: outside MCP clients (with a valid token and a role with AI access) may use this AI''s tools through /ai-mcp. Default: on.' AS tip,'02810190-e15d-5d34-9099-d35848aaade0' AS uu FROM dual
  UNION ALL SELECT 801321 AS id,'AIG_Setting_McpMaxRequestBytes' AS val,'Largest MCP request (bytes)' AS txt,'Largest request /ai-mcp accepts. Was System Configurator AI_MCP_MAX_REQUEST_BYTES. Default: 1048576 (1 MB).' AS tip,'106d855a-f3b3-5adf-affa-afd9f85a2120' AS uu FROM dual
  UNION ALL SELECT 801322 AS id,'AIG_Setting_McpMaxEmbeddedKb' AS val,'Largest inline file (KB)' AS txt,'Largest file /ai-mcp returns inside the answer; larger files are only linked. Was System Configurator AI_MCP_MAX_EMBEDDED_KB. Default: 2048.' AS tip,'fda17ae0-43e7-5aa4-861d-6766e86747d9' AS uu FROM dual
  UNION ALL SELECT 801288 AS id,'AIG_SettingGroup_Model' AS val,'Model' AS txt,NULL AS tip,'691e1675-4955-4788-ba80-901d00f4190b' AS uu FROM dual
  UNION ALL SELECT 801289 AS id,'AIG_SettingGroup_AWS' AS val,'AWS Bedrock' AS txt,NULL AS tip,'7a5d2197-1dd5-40f1-a357-77a5311182e8' AS uu FROM dual
  UNION ALL SELECT 801290 AS id,'AIG_SettingGroup_Local' AS val,'Local behaviour' AS txt,NULL AS tip,'4e32be84-b63f-4629-a82a-f6f0eb19922f' AS uu FROM dual
  UNION ALL SELECT 801323 AS id,'AIG_SettingGroup_Queries' AS val,'Data queries' AS txt,NULL AS tip,'0ece6f09-4b22-5bae-b1e0-33df295de807' AS uu FROM dual
  UNION ALL SELECT 801324 AS id,'AIG_SettingGroup_Knowledge' AS val,'Knowledge search' AS txt,NULL AS tip,'c3319089-6643-5c91-a96f-8a93fe94805f' AS uu FROM dual
  UNION ALL SELECT 801325 AS id,'AIG_SettingGroup_Chat' AS val,'Chat' AS txt,NULL AS tip,'1b4b0ce1-2f9c-597a-81f2-dc2d0bd8fda8' AS uu FROM dual
  UNION ALL SELECT 801326 AS id,'AIG_SettingGroup_Mcp' AS val,'MCP' AS txt,NULL AS tip,'c0f8593e-5298-5b19-b5d4-a2f1f84276f9' AS uu FROM dual) v
WHERE NOT EXISTS (SELECT 1 FROM AD_Message m WHERE m.AD_Message_ID=v.id OR m.Value=v.val)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU)
SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',SYSDATE,100,SYSDATE,100,COALESCE(v.txt,m.MsgText),m.MsgTip,
  CASE WHEN v.txt IS NOT NULL AND m.MsgTip IS NULL THEN 'Y' ELSE 'N' END,generate_uuid()
FROM AD_Message m JOIN AD_Language l ON l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N'
LEFT JOIN (SELECT 801280 AS id,'sk_SK' AS lang,'Premýšľanie' AS txt FROM dual
  UNION ALL SELECT 801280 AS id,'cs_CZ' AS lang,'Přemýšlení' AS txt FROM dual
  UNION ALL SELECT 801280 AS id,'hu_HU' AS lang,'Gondolkodás' AS txt FROM dual
  UNION ALL SELECT 801280 AS id,'es_CO' AS lang,'Razonamiento' AS txt FROM dual
  UNION ALL SELECT 801281 AS id,'sk_SK' AS lang,'Úsilie' AS txt FROM dual
  UNION ALL SELECT 801281 AS id,'cs_CZ' AS lang,'Úsilí' AS txt FROM dual
  UNION ALL SELECT 801281 AS id,'hu_HU' AS lang,'Erőfeszítés' AS txt FROM dual
  UNION ALL SELECT 801281 AS id,'es_CO' AS lang,'Esfuerzo' AS txt FROM dual
  UNION ALL SELECT 801282 AS id,'sk_SK' AS lang,'Dĺžka odpovede (tokeny)' AS txt FROM dual
  UNION ALL SELECT 801282 AS id,'cs_CZ' AS lang,'Délka odpovědi (tokeny)' AS txt FROM dual
  UNION ALL SELECT 801282 AS id,'hu_HU' AS lang,'Válasz hossza (token)' AS txt FROM dual
  UNION ALL SELECT 801282 AS id,'es_CO' AS lang,'Longitud de la respuesta (tokens)' AS txt FROM dual
  UNION ALL SELECT 801283 AS id,'sk_SK' AS lang,'Teplota' AS txt FROM dual
  UNION ALL SELECT 801283 AS id,'cs_CZ' AS lang,'Teplota' AS txt FROM dual
  UNION ALL SELECT 801283 AS id,'hu_HU' AS lang,'Hőmérséklet' AS txt FROM dual
  UNION ALL SELECT 801283 AS id,'es_CO' AS lang,'Temperatura' AS txt FROM dual
  UNION ALL SELECT 801284 AS id,'sk_SK' AS lang,'Región AWS' AS txt FROM dual
  UNION ALL SELECT 801284 AS id,'cs_CZ' AS lang,'Region AWS' AS txt FROM dual
  UNION ALL SELECT 801284 AS id,'hu_HU' AS lang,'AWS régió' AS txt FROM dual
  UNION ALL SELECT 801284 AS id,'es_CO' AS lang,'Región de AWS' AS txt FROM dual
  UNION ALL SELECT 801285 AS id,'sk_SK' AS lang,'Časový limit (sekundy)' AS txt FROM dual
  UNION ALL SELECT 801285 AS id,'cs_CZ' AS lang,'Časový limit (sekundy)' AS txt FROM dual
  UNION ALL SELECT 801285 AS id,'hu_HU' AS lang,'Időkorlát (másodperc)' AS txt FROM dual
  UNION ALL SELECT 801285 AS id,'es_CO' AS lang,'Tiempo de espera (segundos)' AS txt FROM dual
  UNION ALL SELECT 801286 AS id,'sk_SK' AS lang,'Model pre vektory' AS txt FROM dual
  UNION ALL SELECT 801286 AS id,'cs_CZ' AS lang,'Model pro vektory' AS txt FROM dual
  UNION ALL SELECT 801286 AS id,'hu_HU' AS lang,'Vektorizáló modell' AS txt FROM dual
  UNION ALL SELECT 801286 AS id,'es_CO' AS lang,'Modelo de embeddings' AS txt FROM dual
  UNION ALL SELECT 801287 AS id,'sk_SK' AS lang,'Zapisovať požiadavky do logu' AS txt FROM dual
  UNION ALL SELECT 801287 AS id,'cs_CZ' AS lang,'Zapisovat požadavky do logu' AS txt FROM dual
  UNION ALL SELECT 801287 AS id,'hu_HU' AS lang,'Kérések naplózása' AS txt FROM dual
  UNION ALL SELECT 801287 AS id,'es_CO' AS lang,'Registrar solicitudes' AS txt FROM dual
  UNION ALL SELECT 801309 AS id,'sk_SK' AS lang,'Voľné SQL' AS txt FROM dual
  UNION ALL SELECT 801309 AS id,'cs_CZ' AS lang,'Volné SQL' AS txt FROM dual
  UNION ALL SELECT 801309 AS id,'hu_HU' AS lang,'Szabad SQL' AS txt FROM dual
  UNION ALL SELECT 801309 AS id,'es_CO' AS lang,'SQL libre' AS txt FROM dual
  UNION ALL SELECT 801310 AS id,'sk_SK' AS lang,'Riadky na dopyt' AS txt FROM dual
  UNION ALL SELECT 801310 AS id,'cs_CZ' AS lang,'Řádky na dotaz' AS txt FROM dual
  UNION ALL SELECT 801310 AS id,'hu_HU' AS lang,'Sorok lekérdezésenként' AS txt FROM dual
  UNION ALL SELECT 801310 AS id,'es_CO' AS lang,'Filas por consulta' AS txt FROM dual
  UNION ALL SELECT 801311 AS id,'sk_SK' AS lang,'Časový limit dopytu (sekundy)' AS txt FROM dual
  UNION ALL SELECT 801311 AS id,'cs_CZ' AS lang,'Časový limit dotazu (sekundy)' AS txt FROM dual
  UNION ALL SELECT 801311 AS id,'hu_HU' AS lang,'Lekérdezés időkorlátja (másodperc)' AS txt FROM dual
  UNION ALL SELECT 801311 AS id,'es_CO' AS lang,'Tiempo máximo de consulta (segundos)' AS txt FROM dual
  UNION ALL SELECT 801312 AS id,'sk_SK' AS lang,'Neúspešné dopyty pred zastavením' AS txt FROM dual
  UNION ALL SELECT 801312 AS id,'cs_CZ' AS lang,'Neúspěšné dotazy před zastavením' AS txt FROM dual
  UNION ALL SELECT 801312 AS id,'hu_HU' AS lang,'Sikertelen lekérdezések leállás előtt' AS txt FROM dual
  UNION ALL SELECT 801312 AS id,'es_CO' AS lang,'Consultas fallidas antes de detenerse' AS txt FROM dual
  UNION ALL SELECT 801313 AS id,'sk_SK' AS lang,'Riadky readTable' AS txt FROM dual
  UNION ALL SELECT 801313 AS id,'cs_CZ' AS lang,'Řádky readTable' AS txt FROM dual
  UNION ALL SELECT 801313 AS id,'hu_HU' AS lang,'readTable sorok' AS txt FROM dual
  UNION ALL SELECT 801313 AS id,'es_CO' AS lang,'Filas de readTable' AS txt FROM dual
  UNION ALL SELECT 801314 AS id,'sk_SK' AS lang,'Limit riadkov readTable' AS txt FROM dual
  UNION ALL SELECT 801314 AS id,'cs_CZ' AS lang,'Limit řádků readTable' AS txt FROM dual
  UNION ALL SELECT 801314 AS id,'hu_HU' AS lang,'readTable sorkorlát' AS txt FROM dual
  UNION ALL SELECT 801314 AS id,'es_CO' AS lang,'Límite de filas de readTable' AS txt FROM dual
  UNION ALL SELECT 801315 AS id,'sk_SK' AS lang,'Najnižšia zhoda' AS txt FROM dual
  UNION ALL SELECT 801315 AS id,'cs_CZ' AS lang,'Nejnižší shoda' AS txt FROM dual
  UNION ALL SELECT 801315 AS id,'hu_HU' AS lang,'Legkisebb egyezés' AS txt FROM dual
  UNION ALL SELECT 801315 AS id,'es_CO' AS lang,'Puntuación mínima' AS txt FROM dual
  UNION ALL SELECT 801316 AS id,'sk_SK' AS lang,'Nájdené texty' AS txt FROM dual
  UNION ALL SELECT 801316 AS id,'cs_CZ' AS lang,'Nalezené texty' AS txt FROM dual
  UNION ALL SELECT 801316 AS id,'hu_HU' AS lang,'Találatok' AS txt FROM dual
  UNION ALL SELECT 801316 AS id,'es_CO' AS lang,'Resultados de conocimiento' AS txt FROM dual
  UNION ALL SELECT 801317 AS id,'sk_SK' AS lang,'Pamäť konverzácie (správy)' AS txt FROM dual
  UNION ALL SELECT 801317 AS id,'cs_CZ' AS lang,'Paměť konverzace (zprávy)' AS txt FROM dual
  UNION ALL SELECT 801317 AS id,'hu_HU' AS lang,'Beszélgetés memóriája (üzenetek)' AS txt FROM dual
  UNION ALL SELECT 801317 AS id,'es_CO' AS lang,'Memoria de la conversación (mensajes)' AS txt FROM dual
  UNION ALL SELECT 801318 AS id,'sk_SK' AS lang,'Zobrazovať odpoveď počas písania' AS txt FROM dual
  UNION ALL SELECT 801318 AS id,'cs_CZ' AS lang,'Zobrazovat odpověď během psaní' AS txt FROM dual
  UNION ALL SELECT 801318 AS id,'hu_HU' AS lang,'Válasz megjelenítése írás közben' AS txt FROM dual
  UNION ALL SELECT 801318 AS id,'es_CO' AS lang,'Mostrar la respuesta mientras se escribe' AS txt FROM dual
  UNION ALL SELECT 801319 AS id,'sk_SK' AS lang,'Externé MCP servery' AS txt FROM dual
  UNION ALL SELECT 801319 AS id,'cs_CZ' AS lang,'Externí MCP servery' AS txt FROM dual
  UNION ALL SELECT 801319 AS id,'hu_HU' AS lang,'Külső MCP szerverek' AS txt FROM dual
  UNION ALL SELECT 801319 AS id,'es_CO' AS lang,'Servidores MCP externos' AS txt FROM dual
  UNION ALL SELECT 801320 AS id,'sk_SK' AS lang,'MCP endpoint /ai-mcp' AS txt FROM dual
  UNION ALL SELECT 801320 AS id,'cs_CZ' AS lang,'MCP endpoint /ai-mcp' AS txt FROM dual
  UNION ALL SELECT 801320 AS id,'hu_HU' AS lang,'MCP végpont /ai-mcp' AS txt FROM dual
  UNION ALL SELECT 801320 AS id,'es_CO' AS lang,'Endpoint MCP /ai-mcp' AS txt FROM dual
  UNION ALL SELECT 801321 AS id,'sk_SK' AS lang,'Najväčšia MCP požiadavka (bajty)' AS txt FROM dual
  UNION ALL SELECT 801321 AS id,'cs_CZ' AS lang,'Největší MCP požadavek (bajty)' AS txt FROM dual
  UNION ALL SELECT 801321 AS id,'hu_HU' AS lang,'Legnagyobb MCP kérés (bájt)' AS txt FROM dual
  UNION ALL SELECT 801321 AS id,'es_CO' AS lang,'Solicitud MCP máxima (bytes)' AS txt FROM dual
  UNION ALL SELECT 801322 AS id,'sk_SK' AS lang,'Najväčší vložený súbor (KB)' AS txt FROM dual
  UNION ALL SELECT 801322 AS id,'cs_CZ' AS lang,'Největší vložený soubor (KB)' AS txt FROM dual
  UNION ALL SELECT 801322 AS id,'hu_HU' AS lang,'Legnagyobb beágyazott fájl (KB)' AS txt FROM dual
  UNION ALL SELECT 801322 AS id,'es_CO' AS lang,'Archivo incrustado máximo (KB)' AS txt FROM dual
  UNION ALL SELECT 801288 AS id,'sk_SK' AS lang,'Model' AS txt FROM dual
  UNION ALL SELECT 801288 AS id,'cs_CZ' AS lang,'Model' AS txt FROM dual
  UNION ALL SELECT 801288 AS id,'hu_HU' AS lang,'Modell' AS txt FROM dual
  UNION ALL SELECT 801288 AS id,'es_CO' AS lang,'Modelo' AS txt FROM dual
  UNION ALL SELECT 801289 AS id,'sk_SK' AS lang,'AWS Bedrock' AS txt FROM dual
  UNION ALL SELECT 801289 AS id,'cs_CZ' AS lang,'AWS Bedrock' AS txt FROM dual
  UNION ALL SELECT 801289 AS id,'hu_HU' AS lang,'AWS Bedrock' AS txt FROM dual
  UNION ALL SELECT 801289 AS id,'es_CO' AS lang,'AWS Bedrock' AS txt FROM dual
  UNION ALL SELECT 801290 AS id,'sk_SK' AS lang,'Správanie servera' AS txt FROM dual
  UNION ALL SELECT 801290 AS id,'cs_CZ' AS lang,'Chování serveru' AS txt FROM dual
  UNION ALL SELECT 801290 AS id,'hu_HU' AS lang,'Szerver működése' AS txt FROM dual
  UNION ALL SELECT 801290 AS id,'es_CO' AS lang,'Comportamiento del servidor' AS txt FROM dual
  UNION ALL SELECT 801323 AS id,'sk_SK' AS lang,'Dopyty na dáta' AS txt FROM dual
  UNION ALL SELECT 801323 AS id,'cs_CZ' AS lang,'Dotazy na data' AS txt FROM dual
  UNION ALL SELECT 801323 AS id,'hu_HU' AS lang,'Adatlekérdezések' AS txt FROM dual
  UNION ALL SELECT 801323 AS id,'es_CO' AS lang,'Consultas de datos' AS txt FROM dual
  UNION ALL SELECT 801324 AS id,'sk_SK' AS lang,'Vyhľadávanie znalostí' AS txt FROM dual
  UNION ALL SELECT 801324 AS id,'cs_CZ' AS lang,'Vyhledávání znalostí' AS txt FROM dual
  UNION ALL SELECT 801324 AS id,'hu_HU' AS lang,'Tudáskeresés' AS txt FROM dual
  UNION ALL SELECT 801324 AS id,'es_CO' AS lang,'Búsqueda de conocimiento' AS txt FROM dual
  UNION ALL SELECT 801325 AS id,'sk_SK' AS lang,'Chat' AS txt FROM dual
  UNION ALL SELECT 801325 AS id,'cs_CZ' AS lang,'Chat' AS txt FROM dual
  UNION ALL SELECT 801325 AS id,'hu_HU' AS lang,'Csevegés' AS txt FROM dual
  UNION ALL SELECT 801325 AS id,'es_CO' AS lang,'Chat' AS txt FROM dual
  UNION ALL SELECT 801326 AS id,'sk_SK' AS lang,'MCP' AS txt FROM dual
  UNION ALL SELECT 801326 AS id,'cs_CZ' AS lang,'MCP' AS txt FROM dual
  UNION ALL SELECT 801326 AS id,'hu_HU' AS lang,'MCP' AS txt FROM dual
  UNION ALL SELECT 801326 AS id,'es_CO' AS lang,'MCP' AS txt FROM dual) v
  ON v.id=m.AD_Message_ID AND v.lang=l.AD_Language
WHERE m.AD_Message_ID IN (801280,801281,801282,801283,801284,801285,801286,801287,801309,801310,801311,801312,801313,801314,801315,801316,801317,801318,801319,801320,801321,801322,801288,801289,801290,801323,801324,801325,801326)
AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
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
