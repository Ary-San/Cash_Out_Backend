-- Desde que fecha ya se le pidio el historico al proveedor: al subir market.history-years,
-- los activos guardados con menos anos se completan hacia atras una sola vez.
ALTER TABLE public.assets ADD COLUMN history_from date;
