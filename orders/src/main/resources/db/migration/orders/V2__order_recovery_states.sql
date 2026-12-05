alter table orders add column abandon_reason text;
alter table orders drop constraint orders_status_known;
alter table orders add constraint orders_status_known
    check (status in ('RESERVING', 'PENDING_SUBMISSION', 'RELEASING', 'ABANDONED'));
alter table orders add constraint orders_abandon_reason_known
    check (abandon_reason in ('INSUFFICIENT_BALANCE', 'REFERENCE_CLOSED'));
alter table orders add constraint orders_abandon_reason_when_given_up
    check ((status in ('RELEASING', 'ABANDONED')) = (abandon_reason is not null));
