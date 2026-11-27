-- Sesiones activas: cada inicio de sesion es una sesion (session_id) que conserva su
-- identidad aunque el refresh token rote. Se guarda desde que dispositivo y lugar
-- aproximado se abrio, para que la persona reconozca las suyas y cierre las ajenas.
--
-- location es aproximada (de la IP, calculada por Vercel): ciudad o distrito y region.
-- ip_address se guarda para mostrarla tapada a medias; nunca se manda a terceros.

ALTER TABLE public.refresh_tokens ADD COLUMN session_id character varying(36);
ALTER TABLE public.refresh_tokens ADD COLUMN device character varying(120);
ALTER TABLE public.refresh_tokens ADD COLUMN ip_address character varying(64);
ALTER TABLE public.refresh_tokens ADD COLUMN location character varying(120);
ALTER TABLE public.refresh_tokens ADD COLUMN session_started_at timestamp(6) without time zone;
ALTER TABLE public.refresh_tokens ADD COLUMN last_used_at timestamp(6) without time zone;

CREATE INDEX idx_refresh_tokens_session ON public.refresh_tokens USING btree (session_id);
