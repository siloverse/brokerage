create table hold_references (
    reference  uuid        primary key,
    state      text        not null,
    closed_at  timestamptz,
    constraint hold_references_state_known     check (state in ('OPEN', 'CLOSED')),
    constraint hold_references_closed_has_time check ((state = 'CLOSED') = (closed_at is not null))
);

insert into hold_references (reference, state, closed_at)
select reference,
       case when released > 0 then 'CLOSED' else 'OPEN' end,
       case when released > 0 then now() end
from holds;

alter table holds
    add constraint holds_reference_known
    foreign key (reference) references hold_references (reference);