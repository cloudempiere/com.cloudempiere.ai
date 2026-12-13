-- CLD-3132: the System Administrator role may use the AI assistant (ADR-058, AI Access Level All). It configures the
-- providers and runs the RAG ingestion; with None its chat failed. Only role 0: other roles stay as they are.
SET SQLBLANKLINES ON
SET DEFINE OFF

SELECT register_migration_script('202612132200_CLD-3132.sql') FROM dual
;

UPDATE AD_Role SET AIAccessLevel='A', Updated=SYSDATE, UpdatedBy=100
WHERE AD_Role_ID=0 AND (AIAccessLevel IS NULL OR AIAccessLevel='N')
;
