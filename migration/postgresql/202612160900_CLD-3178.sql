-- CLD-3178: texts of the file upload in the AI chat (AIChatUpload, DocumentInboxFileReceiver, ADR-023)
-- AD_Message ids from the clde-hub centralid broker (committed 2026-12-16 for CLD-3178, Norbert Bede).
-- The script can run again: every insert checks first.
SELECT register_migration_script('202612160900_CLD-3178.sql') FROM dual
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU)
SELECT v.id,0,0,'Y',TO_TIMESTAMP('2026-12-16 09:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-16 09:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),v.val,v.txt,NULL,'I','MM02',CAST(v.uu AS UUID) FROM (VALUES
  (801660,'AI_FileUpload','Add a vendor invoice: e-invoice (XML), PDF or photo','055a893e-5c78-454a-b5e6-b3dca44c7563'),
  (801661,'AI_FileInvoiceReady','Invoice {0} has been read. Check the plan and press Apply to create the draft.','e4c2fdf8-958a-4ae0-ac07-f1b68c252524'),
  (801662,'AI_FileInvoiceToCheck','Invoice {0} has been read, but a draft cannot be created yet:{1}','d6c90142-f302-4893-8fd9-f234b3b4b7f8')) AS v(id,val,txt,uu)
WHERE NOT EXISTS (SELECT 1 FROM AD_Message m WHERE m.AD_Message_ID=v.id OR m.Value=v.val)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU)
SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',statement_timestamp(),100,statement_timestamp(),100,COALESCE(v.txt,m.MsgText),m.MsgTip,
  CASE WHEN v.txt IS NOT NULL THEN 'Y' ELSE 'N' END,generate_uuid()
FROM AD_Message m JOIN AD_Language l ON l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N'
LEFT JOIN (VALUES
  ('AI_FileUpload','sk_SK','Pridať dodávateľskú faktúru: e-faktúra (XML), PDF alebo fotka'),
  ('AI_FileUpload','cs_CZ','Přidat dodavatelskou fakturu: e-faktura (XML), PDF nebo fotka'),
  ('AI_FileUpload','hu_HU','Szállítói számla hozzáadása: e-számla (XML), PDF vagy fotó'),
  ('AI_FileUpload','es_CO','Agregar una factura de proveedor: factura electrónica (XML), PDF o foto'),
  ('AI_FileInvoiceReady','sk_SK','Faktúra {0} je načítaná. Skontrolujte návrh a stlačte Použiť, vytvorí sa koncept.'),
  ('AI_FileInvoiceReady','cs_CZ','Faktura {0} je načtená. Zkontrolujte návrh a stiskněte Použít, vytvoří se koncept.'),
  ('AI_FileInvoiceReady','hu_HU','A(z) {0} számla beolvasva. Ellenőrizze a tervet, és nyomja meg az Alkalmaz gombot a piszkozat létrehozásához.'),
  ('AI_FileInvoiceReady','es_CO','La factura {0} se ha leído. Revise el plan y pulse Aplicar para crear el borrador.'),
  ('AI_FileInvoiceToCheck','sk_SK','Faktúra {0} je načítaná, ale koncept sa zatiaľ nedá vytvoriť:{1}'),
  ('AI_FileInvoiceToCheck','cs_CZ','Faktura {0} je načtená, ale koncept zatím nelze vytvořit:{1}'),
  ('AI_FileInvoiceToCheck','hu_HU','A(z) {0} számla beolvasva, de a piszkozat még nem hozható létre:{1}'),
  ('AI_FileInvoiceToCheck','es_CO','La factura {0} se ha leído, pero aún no se puede crear el borrador:{1}')) AS v(val,lang,txt)
  ON v.val=m.Value AND v.lang=l.AD_Language
WHERE m.Value IN ('AI_FileUpload','AI_FileInvoiceReady','AI_FileInvoiceToCheck')
AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;
