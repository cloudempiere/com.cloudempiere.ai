-- CLD-3137: AIG_Provider.ThinkingBudgetTokens (ADR-033: thinking per provider, off by default); AD_Message AIG_Error_AccessDenied
SELECT register_migration_script('202612121500_CLD-3137.sql') FROM dual
;

INSERT INTO AD_Element (AD_Element_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,ColumnName,Name,Description,Help,PrintName,EntityType,AD_Element_UU) VALUES (801336,0,0,'Y',TO_TIMESTAMP('2026-12-12 15:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 15:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'ThinkingBudgetTokens','Thinking Budget Tokens','Thinking the model may do before it answers, in tokens; empty or 0 = no thinking','When set, Anthropic and AWS Bedrock (Claude) providers stream the model''s thinking into the chat timeline. Thinking tokens are billed as output tokens and the answer starts later. The model then runs at temperature 1. Applies to the streaming chat only.','Thinking Budget','MM02','2447f4c1-9f54-4d84-9f49-4d22bb0b2dab')
;

INSERT INTO AD_Column (AD_Column_ID,Version,Name,Description,Help,AD_Table_ID,ColumnName,DefaultValue,FieldLength,IsKey,IsParent,IsMandatory,IsTranslated,IsIdentifier,IsEncrypted,AD_Reference_ID,AD_Reference_Value_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,AD_Element_ID,IsUpdateable,IsSelectionColumn,EntityType,IsAlwaysUpdateable,AD_Column_UU,IsToolbarButton) VALUES (805674,0.0,'Thinking Budget Tokens','Thinking the model may do before it answers, in tokens; empty or 0 = no thinking','When set, Anthropic and AWS Bedrock (Claude) providers stream the model''s thinking into the chat timeline. Thinking tokens are billed as output tokens and the answer starts later. The model then runs at temperature 1. Applies to the streaming chat only.',800202,'ThinkingBudgetTokens',NULL,10,'N','N','N','N','N','N',11,NULL,0,0,'Y',TO_TIMESTAMP('2026-12-12 15:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 15:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),801336,'Y','N','MM02','N','673e6205-6b8d-4fe1-a9f8-cebd99ac1517','N')
;

ALTER TABLE AIG_Provider ADD COLUMN ThinkingBudgetTokens NUMERIC(10) DEFAULT NULL
;

INSERT INTO AD_Field (AD_Field_ID,Name,Description,Help,AD_Tab_ID,AD_Column_ID,IsDisplayed,DisplayLength,SeqNo,IsSameLine,IsHeading,IsFieldOnly,IsEncrypted,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,IsReadOnly,IsCentrallyMaintained,EntityType,AD_Field_UU,IsDisplayedGrid,SeqNoGrid,XPosition,ColumnSpan) VALUES (803941,'Thinking Budget Tokens','Thinking the model may do before it answers, in tokens; empty or 0 = no thinking','When set, Anthropic and AWS Bedrock (Claude) providers stream the model''s thinking into the chat timeline. Thinking tokens are billed as output tokens and the answer starts later. The model then runs at temperature 1. Applies to the streaming chat only.',800210,805674,'Y',10,110,'N','N','N','N',0,0,'Y',TO_TIMESTAMP('2026-12-12 15:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 15:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),'N','Y','MM02','e8498892-37f5-4590-a565-3fc2f024d95e','Y',100,1,2)
;

INSERT INTO AD_Message (MsgType,MsgText,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,AD_Message_ID,Value,EntityType,AD_Message_UU) VALUES ('E','You do not have access to the AI assistant with your current role. What you can do: Switch to a role with AI access, or ask your system administrator for access.',0,0,'Y',TO_TIMESTAMP('2026-12-12 15:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-12 15:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),801233,'AIG_Error_AccessDenied','MM02','3acf396e-c568-446c-9930-7473966c1356')
;

-- Translation rows for the system languages, so a login in another language sees the new column and message (CLD-2438 pattern)
INSERT INTO AD_Element_Trl (AD_Language,AD_Element_ID,Name,PrintName,Description,Help,IsTranslated,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,AD_Element_Trl_UU)
SELECT l.AD_Language,t.AD_Element_ID,t.Name,t.PrintName,t.Description,t.Help,'N',t.AD_Client_ID,t.AD_Org_ID,'Y',statement_timestamp(),100,statement_timestamp(),100,generate_uuid()
FROM AD_Language l, AD_Element t
WHERE l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND t.AD_Element_ID=801336
AND NOT EXISTS (SELECT 1 FROM AD_Element_Trl tt WHERE tt.AD_Language=l.AD_Language AND tt.AD_Element_ID=t.AD_Element_ID)
;

INSERT INTO AD_Column_Trl (AD_Language,AD_Column_ID,Name,Description,Help,IsTranslated,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,AD_Column_Trl_UU)
SELECT l.AD_Language,t.AD_Column_ID,t.Name,t.Description,t.Help,'N',t.AD_Client_ID,t.AD_Org_ID,'Y',statement_timestamp(),100,statement_timestamp(),100,generate_uuid()
FROM AD_Language l, AD_Column t
WHERE l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND t.AD_Column_ID=805674
AND NOT EXISTS (SELECT 1 FROM AD_Column_Trl tt WHERE tt.AD_Language=l.AD_Language AND tt.AD_Column_ID=t.AD_Column_ID)
;

INSERT INTO AD_Field_Trl (AD_Language,AD_Field_ID,Name,Description,Help,IsTranslated,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,AD_Field_Trl_UU)
SELECT l.AD_Language,t.AD_Field_ID,t.Name,t.Description,t.Help,'N',t.AD_Client_ID,t.AD_Org_ID,'Y',statement_timestamp(),100,statement_timestamp(),100,generate_uuid()
FROM AD_Language l, AD_Field t
WHERE l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND t.AD_Field_ID=803941
AND NOT EXISTS (SELECT 1 FROM AD_Field_Trl tt WHERE tt.AD_Language=l.AD_Language AND tt.AD_Field_ID=t.AD_Field_ID)
;

INSERT INTO AD_Message_Trl (AD_Language,AD_Message_ID,MsgText,MsgTip,IsTranslated,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,AD_Message_Trl_UU)
SELECT l.AD_Language,t.AD_Message_ID,t.MsgText,t.MsgTip,'N',t.AD_Client_ID,t.AD_Org_ID,'Y',statement_timestamp(),100,statement_timestamp(),100,generate_uuid()
FROM AD_Language l, AD_Message t
WHERE l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND t.AD_Message_ID=801233
AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl tt WHERE tt.AD_Language=l.AD_Language AND tt.AD_Message_ID=t.AD_Message_ID)
;
