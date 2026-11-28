-- El ultimo correo (o movimiento) de cada suscripcion, aunque no sea un cobro: asi
-- siempre se puede mostrar algo ("ultimo aviso: 12 nov, renovacion") y no un hueco.
ALTER TABLE public.subscriptions ADD COLUMN last_event character varying(16);
ALTER TABLE public.subscriptions ADD COLUMN last_event_date date;
