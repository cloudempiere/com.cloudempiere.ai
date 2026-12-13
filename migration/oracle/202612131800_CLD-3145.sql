-- CLD-3145, ADR-070: no model names in the plugin. Every provider names its chat model (Model Name) and its
-- embedding model (setting embeddingModel); prices come only from AIG_ModelPricing.
SET SQLBLANKLINES ON
SET DEFINE OFF

SELECT register_migration_script('202612131800_CLD-3145.sql') FROM dual
;

-- Provider settings schema: thinking "adaptive"; temperature and the embedding model have no default
UPDATE AD_JsonSchema SET jsondata=
  TO_CLOB('{"$schema":"https://json-schema.org/draft/2020-12/schema","$id":"https://schemas.cloudempiere.com/ai/provider-settings/1.0.0","title":"AI provider settings","description":"Model settings of one AI provider (AD_Dataset document ai.provider on its AIG_Provider record). Every key is optional: a key that is not set is not sent, so the model''s own default applies. Groups: Model (what the model does), AWS Bedrock (the AWS connection), Local behaviour (how this server calls the model).","$comment":"CLD-3146, CLD-3145, ADR-069, ADR-070. Nothing here depends on a model: the administrator sets what the model accepts. Read through com.cloudempiere.ai.settings.AIDatasets (only documents owned by the provider''s tenant) and ProviderSettings; defaults in AIDefaults; list in docs/reference/SETTINGS.md. Registered as AD_JsonSchema ai/provider-settings 1.0.0; the migration 202612131800_CLD-3145 holds this file (ProviderSettingsTest).","type":"object","additionalProperties":false,"x-anchors":["AIG_Provider"],"properties":{"thinking":{"type":"string","oneOf":[{"const":"off","title":"Off"},{"const":"adaptive","title":"Adaptive"},{"const":"on","title":"On, with a token budget"}],"default":"off","title":"Thinking","x-label":"AIG_Setting_Thinking","x-field-group":"AIG_SettingGroup_Model","description":"Adaptive: the model decides how much to think, guided by the effort; use it for current models (Claude 4.6 and later). On: the model thinks within a token budget set by the effort; for older models (Claude 4.5 and earlier), which do not know adaptive thinking. Off: no thinking is requested; a model that always thinks (e.g. Claude Opus 5.5) still does. Only the streaming chat requests thinking, with Anthropic and AWS Bedrock, and shows it in the timeline. Thinking is billed as output and the answer starts later. Default: off.","propertyOrder":10},"effort":{"type":"string","oneOf":[{"const":"low","title":"Low"},{"const":"medium","title":"Medium"},{"const":"high","title":"High"},{"const":"xhigh","title":"Extra high"},{"const":"max","title":"Maximum"}],"title":"Effort","x-label":"AIG_Setting_Effort","description":"How much the model thinks and works on an answer: low for short lookups, high for analysis. Higher effort costs more and takes longer. With thinking on, it sets the token budget instead (low 2048 … max 32768). Empty: not sent, the model''s default. Older models (Claude 4.5 and earlier) reject it unless thinking is on.","$comment":"Sent as output_config.effort with thinking off or adaptive; with thinking on it sets the budget (AIDefaults.THINKING_BUDGET_BY_EFFORT), which also sizes the thinking headroom of adaptive thinking.","propertyOrder":20},"maxTokens":{"type":"integer","minimum":1024,"maximum":128000,"default":4096,"title":"Answer length (tokens)","x-label":"AIG_Setting_MaxTokens","description":"The longest answer in tokens (about 0.75 words each). With thinking on or adaptive, room for the thinking comes on top. A model that always thinks spends part of it on t')
  || TO_CLOB('hinking: raise it, or set thinking to adaptive. Default: 4096.","propertyOrder":30},"temperature":{"type":"number","minimum":0,"maximum":1,"title":"Temperature","x-label":"AIG_Setting_Temperature","description":"Randomness of the answer, 0 to 1: lower is more predictable. Empty: not sent, the model''s default. Set it only for a model that accepts it: current Claude models (4.7 and later) reject it. With thinking on it is 1.","propertyOrder":40},"embeddingModel":{"type":"string","minLength":1,"title":"Embedding model","x-label":"AIG_Setting_EmbeddingModel","description":"Model that turns text into vectors for the knowledge search (RAG), e.g. amazon.titan-embed-text-v2:0 on AWS Bedrock. It must give 1024 dimensions. Required for the knowledge search: there is no built-in model.","$comment":"Only the System provider''s embedding model fills AIG_Embedding (ADR-066); vector(1024).","propertyOrder":50},"region":{"type":"string","pattern":"^[a-z]{2}(-[a-z]+)+-[0-9]+$","title":"AWS region","x-label":"AIG_Setting_Region","x-field-group":"AIG_SettingGroup_AWS","description":"AWS Bedrock region, e.g. eu-central-1. Overrides a region at the end of the API key (accessKeyId:secretAccessKey:region). Default: the region in the API key, else us-east-1.","examples":["eu-central-1","us-east-1"],"propertyOrder":60},"timeoutSeconds":{"type":"integer","minimum":10,"maximum":900,"default":300,"title":"Timeout (seconds)","x-label":"AIG_Setting_TimeoutSeconds","x-field-group":"AIG_SettingGroup_Local","description":"How long this server waits for the model''s answer before it gives up. Raise it for long answers with thinking. Default: 300.","propertyOrder":70},"logRequests":{"type":"boolean","default":false,"title":"Log requests","x-label":"AIG_Setting_LogRequests","description":"Writes each request and answer, prompts and ERP data included, to the server log. For troubleshooting only; turn it off again. Default: off.","propertyOrder":80}}}'),
  Updated=SYSDATE, UpdatedBy=100 WHERE JsonSchemaURI='https://schemas.cloudempiere.com/ai/provider-settings/1.0.0'
;

-- A provider without a Model Name gets the model it used until now (Anthropic API and Bedrock: Claude Opus 5.5)
UPDATE AIG_Provider SET ModelName=CASE AIGProviderType WHEN 'ANT' THEN 'claude-opus-5-5' WHEN 'ABE' THEN 'global.anthropic.claude-opus-5-5' WHEN 'SAT' THEN 'claude-sonnet-4-20250514' WHEN 'OLL' THEN 'llama3.2' WHEN 'MOA' THEN 'llama3.2' END, Updated=SYSDATE, UpdatedBy=100
WHERE (ModelName IS NULL OR TRIM(ModelName) IS NULL) AND AIGProviderType IN ('ANT','ABE','SAT','OLL','MOA')
;

-- A provider without the setting embeddingModel gets the embedding model it used until now:
-- into its settings document, or a new document
UPDATE AD_Dataset d SET jsondata=JSON_MERGEPATCH(d.jsondata, '{"embeddingModel":"' || (SELECT CASE p.AIGProviderType WHEN 'ANT' THEN 'amazon.titan-embed-text-v2:0' WHEN 'ABE' THEN 'amazon.titan-embed-text-v2:0' WHEN 'SAT' THEN 'text-embedding-3-small' WHEN 'OLL' THEN 'nomic-embed-text' WHEN 'MOA' THEN 'nomic-embed-text' END FROM AIG_Provider p WHERE p.AIG_Provider_ID=d.Record_ID) || '"}' RETURNING CLOB), Revision=d.Revision+1, Updated=SYSDATE, UpdatedBy=100
WHERE d.Value='ai.provider' AND d.AD_Table_ID=(SELECT AD_Table_ID FROM AD_Table WHERE TableName='AIG_Provider') AND NOT JSON_EXISTS(d.jsondata, '$.embeddingModel')
  AND EXISTS (SELECT 1 FROM AIG_Provider p WHERE p.AIG_Provider_ID=d.Record_ID AND p.AIGProviderType IN ('ANT','ABE','SAT','OLL','MOA'))
;

INSERT INTO AD_Dataset (AD_Dataset_ID,AD_Dataset_UU,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,Name,AD_Table_ID,Record_ID,AD_JsonSchema_ID,DatasetType,Revision,jsondata)
SELECT nextidfunc((SELECT AD_Sequence_ID FROM AD_Sequence WHERE Name='AD_Dataset' AND IsTableID='Y' AND AD_Client_ID=0),'N'),generate_uuid(),p.AD_Client_ID,0,'Y',SYSDATE,100,SYSDATE,100,'ai.provider','ai.provider',(SELECT AD_Table_ID FROM AD_Table WHERE TableName='AIG_Provider'),p.AIG_Provider_ID,(SELECT AD_JsonSchema_ID FROM AD_JsonSchema WHERE JsonSchemaURI='https://schemas.cloudempiere.com/ai/provider-settings/1.0.0'),'D',1,'{"embeddingModel":"' || CASE p.AIGProviderType WHEN 'ANT' THEN 'amazon.titan-embed-text-v2:0' WHEN 'ABE' THEN 'amazon.titan-embed-text-v2:0' WHEN 'SAT' THEN 'text-embedding-3-small' WHEN 'OLL' THEN 'nomic-embed-text' WHEN 'MOA' THEN 'nomic-embed-text' END || '"}'
FROM AIG_Provider p WHERE p.AIGProviderType IN ('ANT','ABE','SAT','OLL','MOA') AND NOT EXISTS (SELECT 1 FROM AD_Dataset d WHERE d.Value='ai.provider'
  AND d.Record_ID=p.AIG_Provider_ID AND d.AD_Table_ID=(SELECT AD_Table_ID FROM AD_Table WHERE TableName='AIG_Provider'))
;

-- Prices, USD per million tokens, as System rows. A row prices every model ID that contains its ModelName
-- (claude-opus-5-5 also prices eu.anthropic.claude-opus-5-5); the longest match wins. The 5.5 rows are the
-- Anthropic API list prices; the family rows (opus, sonnet, ...) are the estimates the plugin had built in
-- before CLD-3145. Bedrock prices differ: add a row for the Bedrock provider (AIG_Provider_ID) to use them.
INSERT INTO AIG_ModelPricing (AIG_ModelPricing_ID,AD_Client_ID,AD_Org_ID,Created,CreatedBy,Updated,UpdatedBy,IsActive,AIG_ModelPricing_UU,AIG_Provider_ID,ModelName,InputCostPerMToken,OutputCostPerMToken,C_Currency_ID,ValidFrom)
SELECT nextidfunc((SELECT AD_Sequence_ID FROM AD_Sequence WHERE Name='AIG_ModelPricing' AND IsTableID='Y' AND AD_Client_ID=0),'N'),0,0,SYSDATE,100,SYSDATE,100,'Y',v.uu,NULL,v.mn,v.ic,v.oc,100,TO_DATE('2026-01-01','YYYY-MM-DD')
FROM (SELECT '96d4c951-39d1-5e57-94da-5f5f49baf24c' AS uu, 'claude-opus-5-5' AS mn, 4 AS ic, 20 AS oc FROM dual
UNION ALL SELECT 'd14ccbe5-966c-5a2a-b81a-57cce8280847' AS uu, 'claude-sonnet-5-5' AS mn, 2 AS ic, 10 AS oc FROM dual
UNION ALL SELECT '7dfdb8ad-1df6-5083-9245-d3154477d759' AS uu, 'claude-haiku-5-5' AS mn, 0.10 AS ic, 0.50 AS oc FROM dual
UNION ALL SELECT '55c50929-805d-5fca-a2f7-0f1fc250630a' AS uu, 'opus' AS mn, 15 AS ic, 75 AS oc FROM dual
UNION ALL SELECT 'b676bbde-0d26-5eb8-9159-204e22c0add4' AS uu, 'sonnet' AS mn, 3 AS ic, 15 AS oc FROM dual
UNION ALL SELECT '50643974-1c78-5853-93d0-be4ff458dc9b' AS uu, 'haiku' AS mn, 0.25 AS ic, 1.25 AS oc FROM dual
UNION ALL SELECT '456f9719-59a9-54e7-9285-f1ffedb921dd' AS uu, 'gpt-4o-mini' AS mn, 0.15 AS ic, 0.6 AS oc FROM dual
UNION ALL SELECT '0027f85e-dc34-551b-a94f-597021094583' AS uu, 'gpt-4' AS mn, 5 AS ic, 15 AS oc FROM dual
UNION ALL SELECT 'f7ca893e-8241-536f-bbb9-0a667a143eb1' AS uu, 'embed' AS mn, 0.02 AS ic, 0 AS oc FROM dual
UNION ALL SELECT '4e1fab35-86ba-5cb3-be76-487272705063' AS uu, 'llama' AS mn, 0 AS ic, 0 AS oc FROM dual
UNION ALL SELECT '75bf13e9-bb75-5586-81ee-3f391589b93f' AS uu, 'mistral' AS mn, 0 AS ic, 0 AS oc FROM dual) v
WHERE NOT EXISTS (SELECT 1 FROM AIG_ModelPricing m WHERE m.AD_Client_ID=0 AND (m.AIG_ModelPricing_UU=v.uu OR LOWER(m.ModelName)=v.mn))
;
