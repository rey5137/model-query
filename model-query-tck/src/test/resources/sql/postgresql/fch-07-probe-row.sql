select ce1_0.id,ce1_0.name from customers ce1_0 where ce1_0.id<=? order by 2 desc,1 offset ? rows fetch first ? rows only
select oe1_0.id,oe1_0.status,oe1_0.total,oe1_0.customer_id from orders oe1_0 where oe1_0.customer_id in (?,?,?) order by 1
select oie1_0.id,oie1_0.product_code,oie1_0.quantity,oie1_0.order_id from order_items oie1_0 where oie1_0.order_id in (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) order by 1
select ce1_0.id from customers ce1_0 where ce1_0.id<=? order by ce1_0.name desc,1 offset ? rows fetch first ? rows only
select ce1_0.id,ce1_0.name from customers ce1_0 where ce1_0.id<=? and ce1_0.id in (?,?,?,?) order by 2 desc,1
select oe1_0.id,oe1_0.status,oe1_0.total,oe1_0.customer_id from orders oe1_0 where oe1_0.customer_id in (?,?,?) order by 1
select oie1_0.id,oie1_0.product_code,oie1_0.quantity,oie1_0.order_id from order_items oie1_0 where oie1_0.order_id in (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) order by 1
