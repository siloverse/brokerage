create table orders (
    id                  bigint       generated always as identity primary key,
    uuid                uuid         not null,
    user_uuid           uuid         not null,
    idempotency_key     uuid         not null,
    instrument          text         not null,
    side                text         not null,
    quantity            bigint       not null,
    limit_price_minor   bigint       not null,
    status              text         not null,
    updated_at          timestamptz  not null default now(),
    created_at          timestamptz  not null default now(),

    constraint orders_uuid_once             unique (uuid),
    constraint orders_idempotency_key_once  unique (user_uuid, idempotency_key),
    constraint orders_side_known            check (side in ('BUY', 'SELL')),
    constraint orders_status_known          check (status in ('RESERVING', 'PENDING_SUBMISSION')),
    constraint orders_quantity_positive     check (quantity > 0),
    constraint orders_limit_price_positive  check (limit_price_minor > 0)
);
