-- CLD-3136 RAG Ingestion (maintenance) process: embeds AD metadata, knowledge entries and other registered sources into
-- AIG_Embedding for the logged-in tenant. Run from the AI menu or from an AD_Scheduler entry (e.g. nightly).
-- Generated with clde-hub generateProcessFromSpec and generateMenuFromSpec, then changed for the generator gaps
-- (CLD-2439), as in CLD-2438: the placeholder ids 1000000/1000001 are the clde-hub centralid ids (committed 2026-12-12
-- for CLD-3136, Norbert Bede): AD_Process 800177, AD_Process_Para 800540 and 800541, AD_Menu 800252; IsReport='N'
-- (the generator sets 'Y' for a Java class); NOT EXISTS guards, so the script also applies where rows exist; the menu
-- node goes only into trees that contain the AI folder 800128; parameter names, help and _Trl rows added.
-- No process access is granted: it is maintenance, an administrator assigns it to the roles that run it.
SELECT register_migration_script('202612120105_CLD-3136.sql') FROM dual
;

INSERT INTO AD_Process (AD_Process_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,Name,
    Description,Help,AccessLevel,EntityType,IsReport,IsBetaFunctionality,AllowMultipleExecution,Classname,AD_Process_UU)
SELECT 800177,0,0,'Y',CURRENT_TIMESTAMP,100,CURRENT_TIMESTAMP,100,'AI_RagIngest','RAG Ingestion (maintenance)',
    'Embed AD metadata and knowledge entries for the AI search (RAG)',
    'Fills the AI knowledge search of the logged-in tenant. Run it as System for the shared dictionary (windows, processes, tables), which every tenant searches, and in each tenant for its knowledge entries and own dictionary objects: once after installing or updating the AI plugin, then scheduled (for example nightly) to pick up dictionary changes. Saved knowledge entries are embedded right away without it. Source Type: blank runs every source (ad_metadata, knowledge_entry and those of other plugins). Force Refresh embeds again even when a source looks up to date. Needs pgvector; when RAG is off the process says why. Each run calls the embedding model and is recorded in AI usage.',
    '6','MM02','N','N','N','com.cloudempiere.ai.process.RagIngest',generate_uuid() FROM dual
WHERE NOT EXISTS (SELECT 1 FROM AD_Process WHERE AD_Process_ID=800177)
;

INSERT INTO AD_Process_Para (AD_Process_Para_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,
    Name,Description,AD_Process_ID,SeqNo,AD_Reference_ID,ColumnName,IsCentrallyMaintained,FieldLength,IsMandatory,
    IsRange,EntityType,AD_Process_Para_UU)
SELECT 800540,0,0,'Y',CURRENT_TIMESTAMP,100,CURRENT_TIMESTAMP,100,'Source Type',
    'Source to embed, e.g. ad_metadata or knowledge_entry; blank = all',800177,10,10,'SourceType','N',60,'N',
    'N','MM02',generate_uuid() FROM dual
WHERE NOT EXISTS (SELECT 1 FROM AD_Process_Para WHERE AD_Process_Para_ID=800540)
;

INSERT INTO AD_Process_Para (AD_Process_Para_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,
    Name,Description,AD_Process_ID,SeqNo,AD_Reference_ID,ColumnName,IsCentrallyMaintained,FieldLength,IsMandatory,
    IsRange,DefaultValue,EntityType,AD_Process_Para_UU)
SELECT 800541,0,0,'Y',CURRENT_TIMESTAMP,100,CURRENT_TIMESTAMP,100,'Force Refresh',
    'Embed again even when the source looks up to date',800177,20,20,'IsForceRefresh','N',1,'Y',
    'N','N','MM02',generate_uuid() FROM dual
WHERE NOT EXISTS (SELECT 1 FROM AD_Process_Para WHERE AD_Process_Para_ID=800541)
;

INSERT INTO AD_Menu (AD_Menu_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Name,Description,
    IsSummary,IsSOTrx,IsReadOnly,Action,AD_Process_ID,EntityType,AD_Menu_UU)
SELECT 800252,0,0,'Y',CURRENT_TIMESTAMP,100,CURRENT_TIMESTAMP,100,'RAG Ingestion (maintenance)',
    'Embed AD metadata and knowledge entries for the AI search (RAG)','N','Y','N','P',800177,'MM02',generate_uuid() FROM dual
WHERE NOT EXISTS (SELECT 1 FROM AD_Menu WHERE AD_Menu_ID=800252)
;

-- In the AI folder (800128), after AI Assistant, in every menu tree that has the folder
INSERT INTO AD_TreeNodeMM (AD_Tree_ID,Node_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,
    Parent_ID,SeqNo)
SELECT t.AD_Tree_ID,800252,0,0,'Y',CURRENT_TIMESTAMP,100,CURRENT_TIMESTAMP,100,800128,9
FROM AD_Tree t WHERE t.TreeType='MM' AND t.AD_Client_ID=0
AND EXISTS (SELECT 1 FROM AD_TreeNodeMM p WHERE p.AD_Tree_ID=t.AD_Tree_ID AND p.Node_ID=800128)
AND NOT EXISTS (SELECT 1 FROM AD_TreeNodeMM e WHERE e.AD_Tree_ID=t.AD_Tree_ID AND e.Node_ID=800252)
;

-- Translation rows, as the application creates them on save (without them a non-base login language misses the entries)
INSERT INTO AD_Process_Trl (AD_Language,AD_Process_ID,Name,Description,Help,IsTranslated,AD_Client_ID,AD_Org_ID,IsActive,
    Created,CreatedBy,Updated,UpdatedBy,AD_Process_Trl_UU)
SELECT l.AD_Language,t.AD_Process_ID,t.Name,t.Description,t.Help,'N',t.AD_Client_ID,t.AD_Org_ID,'Y',
    CURRENT_TIMESTAMP,100,CURRENT_TIMESTAMP,100,generate_uuid()
FROM AD_Language l, AD_Process t
WHERE l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND t.AD_Process_ID=800177
AND NOT EXISTS (SELECT 1 FROM AD_Process_Trl tt WHERE tt.AD_Language=l.AD_Language AND tt.AD_Process_ID=t.AD_Process_ID)
;

INSERT INTO AD_Process_Para_Trl (AD_Language,AD_Process_Para_ID,Name,Description,IsTranslated,AD_Client_ID,AD_Org_ID,
    IsActive,Created,CreatedBy,Updated,UpdatedBy,AD_Process_Para_Trl_UU)
SELECT l.AD_Language,t.AD_Process_Para_ID,t.Name,t.Description,'N',t.AD_Client_ID,t.AD_Org_ID,'Y',
    CURRENT_TIMESTAMP,100,CURRENT_TIMESTAMP,100,generate_uuid()
FROM AD_Language l, AD_Process_Para t
WHERE l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND t.AD_Process_Para_ID IN (800540,800541)
AND NOT EXISTS (SELECT 1 FROM AD_Process_Para_Trl tt WHERE tt.AD_Language=l.AD_Language
    AND tt.AD_Process_Para_ID=t.AD_Process_Para_ID)
;

INSERT INTO AD_Menu_Trl (AD_Language,AD_Menu_ID,Name,Description,IsTranslated,AD_Client_ID,AD_Org_ID,IsActive,Created,
    CreatedBy,Updated,UpdatedBy,AD_Menu_Trl_UU)
SELECT l.AD_Language,t.AD_Menu_ID,t.Name,t.Description,'N',t.AD_Client_ID,t.AD_Org_ID,'Y',
    CURRENT_TIMESTAMP,100,CURRENT_TIMESTAMP,100,generate_uuid()
FROM AD_Language l, AD_Menu t
WHERE l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N' AND t.AD_Menu_ID=800252
AND NOT EXISTS (SELECT 1 FROM AD_Menu_Trl tt WHERE tt.AD_Language=l.AD_Language AND tt.AD_Menu_ID=t.AD_Menu_ID)
;
