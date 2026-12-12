-- CLD-3136 AIG_Embedding.Embedding as vector(1024) with an HNSW index, when pgvector is available
-- RAG stores embeddings with AIGEmbeddingStore (ADR-026, CLD-3136). Every embedding model is asked for 1024 dimensions
-- (Bedrock Titan v2, AI Hub text-embedding-3-small), so the column must be vector(1024).
-- Databases differ: 202512101600_CLD-1601 created vector(768) where pgvector was installed, the iDempiereCLDE
-- replacement 202608241634_CLD-1601 created a VARCHAR column where it was not.
-- Without pgvector this script changes nothing, does not register itself and RAG stays off; the AI health check says
-- why. After installing pgvector (CREATE EXTENSION vector needs a superuser on most servers) the next migration run
-- applies it.
-- Rows with another size are deleted: they cannot be searched against 1024-dimension queries; run the RAG ingestion again.
DO $$
DECLARE
    v_type text;
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'vector') THEN
        BEGIN
            CREATE EXTENSION IF NOT EXISTS vector;
        EXCEPTION WHEN OTHERS THEN
            RAISE NOTICE 'CLD-3136: pgvector not installed (%); AIG_Embedding left as it is, RAG stays off, not registered', SQLERRM;
            RETURN;
        END;
    END IF;

    SELECT format_type(atttypid, atttypmod) INTO v_type
    FROM pg_attribute WHERE attrelid = to_regclass('aig_embedding') AND attname = 'embedding' AND NOT attisdropped;

    IF v_type IS NULL THEN
        RAISE NOTICE 'CLD-3136: AIG_Embedding.Embedding not found; nothing to do, not registered';
        RETURN;
    END IF;

    IF v_type <> 'vector(1024)' THEN
        DROP INDEX IF EXISTS aig_embedding_hnsw_idx;
        DELETE FROM AIG_Embedding;
        EXECUTE 'ALTER TABLE AIG_Embedding ALTER COLUMN Embedding TYPE vector(1024) USING NULL';
        RAISE NOTICE 'CLD-3136: AIG_Embedding.Embedding changed from % to vector(1024)', v_type;
    END IF;

    CREATE INDEX IF NOT EXISTS aig_embedding_hnsw_idx ON AIG_Embedding
        USING hnsw (Embedding vector_cosine_ops) WITH (m = 16, ef_construction = 64);

    -- registered only once the column is in place, so a run without pgvector is repeated later
    PERFORM register_migration_script('202612120100_CLD-3136.sql');
END $$;
