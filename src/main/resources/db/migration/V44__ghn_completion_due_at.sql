alter table orders add column ghn_completion_due_at timestamptz;

create index idx_orders_ghn_completion_due_at
    on orders (ghn_completion_due_at);
