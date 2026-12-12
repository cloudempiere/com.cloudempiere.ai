-- CLD-3136 AIG_Embedding.Embedding as vector(1024): PostgreSQL only (pgvector); nothing to do on Oracle
SELECT register_migration_script('202612120100_CLD-3136.sql') FROM dual
;
