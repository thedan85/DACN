-- V1 pinned the order statuses; the two refund states need the constraint widened.
alter table orders drop constraint chk_orders_status;
alter table orders add constraint chk_orders_status
    check (order_status in ('PENDING', 'CONFIRMED', 'SHIPPING', 'COMPLETED',
                            'CANCELLED', 'REFUND_REQUESTED', 'REFUNDED'));

create table refund_requests (
    id                bigint generated always as identity primary key,
    refund_request_id varchar(255) not null,
    order_id          bigint not null,
    refund_status     varchar(20) not null default 'PENDING',
    refund_reason     text not null,
    requested_at      timestamptz not null default now(),
    decided_at        timestamptz,
    created_at        timestamptz not null default now(),
    updated_at        timestamptz not null default now(),
    constraint uq_refund_requests_business_id unique (refund_request_id),
    constraint uq_refund_requests_order unique (order_id),
    constraint fk_refund_requests_order
        foreign key (order_id) references orders(id) on delete restrict,
    constraint ck_refund_requests_status
        check (refund_status in ('PENDING', 'APPROVED', 'REJECTED')),
    constraint ck_refund_requests_reason
        check (char_length(refund_reason) between 10 and 1000)
);

create index idx_refund_requests_status on refund_requests (refund_status);

-- Supabase grants anon/authenticated on new public objects by default; this
-- table must never be browser-writable.
do $$
declare
    v_role text;
begin
    for v_role in
        select rolname from pg_roles where rolname in ('anon', 'authenticated')
    loop
        execute format('revoke all on table public.refund_requests from %I', v_role);
    end loop;
end;
$$;
