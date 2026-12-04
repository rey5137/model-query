select ce1_0.id,ce1_0.name from customers ce1_0 where ce1_0.id<=? order by 1
select oe1_0.id,oe1_0.status,oe1_0.total,oe1_0.customer_id from orders oe1_0 where oe1_0.customer_id in (?,?,?,?) order by 1
select oe1_0.id,oe1_0.status,oe1_0.total,oe1_0.customer_id from orders oe1_0 where oe1_0.customer_id in (?,?,?,?) order by 1
select oe1_0.id,oe1_0.status,oe1_0.total,oe1_0.customer_id from orders oe1_0 where oe1_0.customer_id in (?,?) order by 1
