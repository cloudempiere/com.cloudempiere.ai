-- CLD-3145: prices of the current Claude models on the Anthropic API, USD per million tokens (System rows).
-- A row matches a model name that starts with its ModelName. Bedrock model IDs (global.anthropic.claude-...)
-- do not match these rows: their prices differ; add a row per provider, else ModelPrices.defaultRates applies.
SELECT register_migration_script('202612131800_CLD-3145.sql') FROM dual
;

INSERT INTO AIG_ModelPricing (AIG_ModelPricing_ID,AD_Client_ID,AD_Org_ID,Created,CreatedBy,Updated,UpdatedBy,IsActive,AIG_ModelPricing_UU,AIG_Provider_ID,ModelName,InputCostPerMToken,OutputCostPerMToken,C_Currency_ID,ValidFrom)
SELECT nextidfunc(CAST((SELECT AD_Sequence_ID FROM AD_Sequence WHERE Name='AIG_ModelPricing' AND IsTableID='Y' AND AD_Client_ID=0) AS INTEGER),'N'),0,0,statement_timestamp(),100,statement_timestamp(),100,'Y','96d4c951-39d1-5e57-94da-5f5f49baf24c',NULL,'claude-opus-5-5',4,20,100,TO_DATE('2026-11-01','YYYY-MM-DD') FROM dual
WHERE NOT EXISTS (SELECT 1 FROM AIG_ModelPricing WHERE AIG_ModelPricing_UU='96d4c951-39d1-5e57-94da-5f5f49baf24c' OR (AD_Client_ID=0 AND ModelName='claude-opus-5-5'))
;

INSERT INTO AIG_ModelPricing (AIG_ModelPricing_ID,AD_Client_ID,AD_Org_ID,Created,CreatedBy,Updated,UpdatedBy,IsActive,AIG_ModelPricing_UU,AIG_Provider_ID,ModelName,InputCostPerMToken,OutputCostPerMToken,C_Currency_ID,ValidFrom)
SELECT nextidfunc(CAST((SELECT AD_Sequence_ID FROM AD_Sequence WHERE Name='AIG_ModelPricing' AND IsTableID='Y' AND AD_Client_ID=0) AS INTEGER),'N'),0,0,statement_timestamp(),100,statement_timestamp(),100,'Y','d14ccbe5-966c-5a2a-b81a-57cce8280847',NULL,'claude-sonnet-5-5',2,10,100,TO_DATE('2026-11-01','YYYY-MM-DD') FROM dual
WHERE NOT EXISTS (SELECT 1 FROM AIG_ModelPricing WHERE AIG_ModelPricing_UU='d14ccbe5-966c-5a2a-b81a-57cce8280847' OR (AD_Client_ID=0 AND ModelName='claude-sonnet-5-5'))
;

INSERT INTO AIG_ModelPricing (AIG_ModelPricing_ID,AD_Client_ID,AD_Org_ID,Created,CreatedBy,Updated,UpdatedBy,IsActive,AIG_ModelPricing_UU,AIG_Provider_ID,ModelName,InputCostPerMToken,OutputCostPerMToken,C_Currency_ID,ValidFrom)
SELECT nextidfunc(CAST((SELECT AD_Sequence_ID FROM AD_Sequence WHERE Name='AIG_ModelPricing' AND IsTableID='Y' AND AD_Client_ID=0) AS INTEGER),'N'),0,0,statement_timestamp(),100,statement_timestamp(),100,'Y','7dfdb8ad-1df6-5083-9245-d3154477d759',NULL,'claude-haiku-5-5',0.10,0.50,100,TO_DATE('2026-11-01','YYYY-MM-DD') FROM dual
WHERE NOT EXISTS (SELECT 1 FROM AIG_ModelPricing WHERE AIG_ModelPricing_UU='7dfdb8ad-1df6-5083-9245-d3154477d759' OR (AD_Client_ID=0 AND ModelName='claude-haiku-5-5'))
;
