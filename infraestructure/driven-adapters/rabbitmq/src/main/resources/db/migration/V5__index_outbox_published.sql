-- Retención del outbox: el limpiador busca las filas YA publicadas más viejas que el plazo.
-- Sin este índice (parcial, como idx_outbox_pending pero para el otro lado) cada lote
-- recorre la tabla completa. Cuesta una escritura extra al marcar un evento como publicado.
CREATE INDEX idx_outbox_published ON outbox (published_at) WHERE published_at IS NOT NULL;
