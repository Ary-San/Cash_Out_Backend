-- Gastos en dolares: se guardan en soles (para saldo, metas y resumen) con el tipo de cambio
-- oficial del BCRP, y conservan el monto original para mostrarlo y filtrarlo.

-- Tipo de cambio venta publicado por el BCRP (S/ por US$), uno por dia habil.
CREATE TABLE public.exchange_rates (
    rate_date date NOT NULL,
    usd_pen numeric(10,4) NOT NULL,
    fetched_at timestamp(6) without time zone NOT NULL
);
ALTER TABLE ONLY public.exchange_rates ADD CONSTRAINT exchange_rates_pkey PRIMARY KEY (rate_date);

-- Pago detectado en dolares: su equivalente en soles y el tipo usado.
ALTER TABLE public.detected_movements ADD COLUMN amount_pen numeric(19,2);
ALTER TABLE public.detected_movements ADD COLUMN exchange_rate numeric(10,4);
ALTER TABLE public.detected_movements ADD COLUMN rate_date date;

-- Gasto que fue en dolares: amount sigue en soles; esto es lo que se pago en la otra moneda.
ALTER TABLE public.expenses ADD COLUMN original_currency character varying(3);
ALTER TABLE public.expenses ADD COLUMN original_amount numeric(19,2);
ALTER TABLE public.expenses ADD COLUMN exchange_rate numeric(10,4);
