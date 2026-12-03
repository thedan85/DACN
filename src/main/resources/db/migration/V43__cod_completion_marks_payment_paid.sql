-- Completion now records COD cash as received. Backfill orders completed
-- before that rule; updated_at is the closest durable completion timestamp.
update payments p
set payment_status = 'CONFIRMED',
    paid_at = coalesce(p.paid_at, o.updated_at)
from orders o
where o.id = p.order_id
  and o.order_status = 'COMPLETED'
  and p.payment_method = 'COD'
  and p.payment_status = 'PENDING';
