-- Formas nuevas de ganar fichas: bienvenida, anotar movimientos, bono diario y el podio de las salas.

ALTER TABLE public.token_transactions DROP CONSTRAINT token_transactions_reason_check;
ALTER TABLE public.token_transactions ADD CONSTRAINT token_transactions_reason_check
    CHECK (((reason)::text = ANY ((ARRAY['GOAL_COMPLETED'::character varying, 'MINIGAME'::character varying,
        'INVESTMENT'::character varying, 'ADJUSTMENT'::character varying, 'RACE_ENTRY'::character varying,
        'RACE_PRIZE'::character varying, 'RACE_REFUND'::character varying, 'WELCOME'::character varying,
        'MOVEMENT'::character varying, 'DAILY_BONUS'::character varying, 'ROOM_PRIZE'::character varying])::text[])));

-- Las cuentas que ya existian reciben la bienvenida una vez, igual que las nuevas
-- (referencia = id del usuario, y el par motivo-referencia es UNIQUE).
WITH welcomed AS (
    INSERT INTO public.token_transactions (amount, balance_after, created_at, reason, reference_id, token_wallet_id)
    SELECT 100, w.token_balance + 100, now(), 'WELCOME', w.user_id, w.id
    FROM public.token_wallets w
    WHERE NOT EXISTS (SELECT 1 FROM public.token_transactions t WHERE t.reason = 'WELCOME' AND t.reference_id = w.user_id)
    RETURNING token_wallet_id
)
UPDATE public.token_wallets w
SET token_balance = token_balance + 100, version = version + 1, updated_at = now()
FROM welcomed
WHERE w.id = welcomed.token_wallet_id;

-- Los tres juegos de practica: las preguntas viven en las apps, el catalogo dice costo y premio.
-- El tema es la llave con la que la app encuentra su contenido.
INSERT INTO public.minigames (title, type, topic, token_cost, max_token_reward, status)
SELECT g.title, g.type, g.topic, 0, 20, 'PUBLISHED'
FROM (VALUES ('Interés compuesto', 'TRIVIA', 'Interés compuesto'),
             ('Apuesta o inversión', 'QUIZ', 'Apuesta o inversión'),
             ('Préstamos', 'SIMULATION', 'Préstamos')) AS g(title, type, topic)
WHERE NOT EXISTS (SELECT 1 FROM public.minigames m WHERE lower(m.topic) = lower(g.topic));
