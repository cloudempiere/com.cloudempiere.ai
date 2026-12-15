-- CLD-3167: texts of the Apply card in the AI chat (AIProposalCard, AI ADR-064 decision 2)
-- AD_Message ids from the clde-hub centralid broker (committed 2026-12-15 for CLD-3167, Norbert Bede).
-- The script can run again: every insert checks first.
SELECT register_migration_script('202612151400_CLD-3167.sql') FROM dual
;

INSERT INTO AD_Message (AD_Message_ID,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,Value,MsgText,MsgTip,MsgType,EntityType,AD_Message_UU)
SELECT v.id,0,0,'Y',TO_TIMESTAMP('2026-12-15 14:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),TO_TIMESTAMP('2026-12-15 14:00:00','YYYY-MM-DD HH24:MI:SS'),toRecordId('AD_User','7803d4f7-a42f-4a02-bc1e-c1d748a3bb80'),v.val,v.txt,NULL,'I','MM02',CAST(v.uu AS UUID) FROM (VALUES
  (801536,'AI_ProposalApply','Apply','603b6b7f-a972-461d-a9a3-fc31c32f28e9'),
  (801537,'AI_ProposalOpen','Open','1a49c5ad-caee-4ae7-a1a6-2fa1c6711781'),
  (801538,'AI_ProposalNothingSaved','Nothing is saved until you press Apply.','4ca7f455-b57d-4379-b938-a71a877dc103'),
  (801539,'AI_ProposalSaved','Saved: {0}','b88f963e-92d9-4a79-a75c-49fa9d93d1e0'),
  (801540,'AI_ProposalNotSaved','The change could not be saved.','32442604-7f2d-4a5e-b3f5-9f598e86703c'),
  (801541,'AI_ProposalNotAllowed','This change cannot be made from the chat.','00739a6a-2cbb-4f86-854b-1b5d4b58e9b1'),
  (801542,'AI_ProposalNeedsSupervisor','This change needs a supervisor''s approval, which the chat does not offer yet. Make it in the window.','d57b5d83-8289-42f2-9a91-312056fddafd')) AS v(id,val,txt,uu)
WHERE NOT EXISTS (SELECT 1 FROM AD_Message m WHERE m.AD_Message_ID=v.id OR m.Value=v.val)
;

INSERT INTO AD_Message_Trl (AD_Message_ID,AD_Language,AD_Client_ID,AD_Org_ID,IsActive,Created,CreatedBy,Updated,UpdatedBy,MsgText,MsgTip,IsTranslated,AD_Message_Trl_UU)
SELECT m.AD_Message_ID,l.AD_Language,0,0,'Y',statement_timestamp(),100,statement_timestamp(),100,COALESCE(v.txt,m.MsgText),m.MsgTip,
  CASE WHEN v.txt IS NOT NULL THEN 'Y' ELSE 'N' END,generate_uuid()
FROM AD_Message m JOIN AD_Language l ON l.IsActive='Y' AND l.IsSystemLanguage='Y' AND l.IsBaseLanguage='N'
LEFT JOIN (VALUES
  (801536,'sk_SK','Použiť'),
  (801536,'cs_CZ','Použít'),
  (801536,'hu_HU','Alkalmaz'),
  (801536,'es_CO','Aplicar'),
  (801537,'sk_SK','Otvoriť'),
  (801537,'cs_CZ','Otevřít'),
  (801537,'hu_HU','Megnyitás'),
  (801537,'es_CO','Abrir'),
  (801538,'sk_SK','Nič sa neuloží, kým nestlačíte Použiť.'),
  (801538,'cs_CZ','Nic se neuloží, dokud nestisknete Použít.'),
  (801538,'hu_HU','Semmi nem kerül mentésre, amíg meg nem nyomja az Alkalmaz gombot.'),
  (801538,'es_CO','No se guarda nada hasta que pulse Aplicar.'),
  (801539,'sk_SK','Uložené: {0}'),
  (801539,'cs_CZ','Uloženo: {0}'),
  (801539,'hu_HU','Mentve: {0}'),
  (801539,'es_CO','Guardado: {0}'),
  (801540,'sk_SK','Zmenu sa nepodarilo uložiť.'),
  (801540,'cs_CZ','Změnu se nepodařilo uložit.'),
  (801540,'hu_HU','A módosítást nem sikerült menteni.'),
  (801540,'es_CO','No se pudo guardar el cambio.'),
  (801541,'sk_SK','Túto zmenu nemožno urobiť z chatu.'),
  (801541,'cs_CZ','Tuto změnu nelze provést z chatu.'),
  (801541,'hu_HU','Ez a módosítás nem végezhető el a csevegésből.'),
  (801541,'es_CO','Este cambio no se puede hacer desde el chat.'),
  (801542,'sk_SK','Táto zmena vyžaduje schválenie nadriadeným, ktoré chat zatiaľ neponúka. Urobte ju v okne.'),
  (801542,'cs_CZ','Tato změna vyžaduje schválení nadřízeným, které chat zatím nenabízí. Proveďte ji v okně.'),
  (801542,'hu_HU','Ehhez a módosításhoz felettesi jóváhagyás kell, amit a csevegés még nem kínál. Végezze el az ablakban.'),
  (801542,'es_CO','Este cambio necesita la aprobación de un supervisor, que el chat aún no ofrece. Hágalo en la ventana.')) AS v(id,lang,txt)
  ON v.id=m.AD_Message_ID AND v.lang=l.AD_Language
WHERE m.AD_Message_ID IN (801536,801537,801538,801539,801540,801541,801542)
AND NOT EXISTS (SELECT 1 FROM AD_Message_Trl t WHERE t.AD_Message_ID=m.AD_Message_ID AND t.AD_Language=l.AD_Language)
;
