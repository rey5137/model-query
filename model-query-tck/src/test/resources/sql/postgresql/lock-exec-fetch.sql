select oe1_0.id,oe1_0.status,oe1_0.total from orders oe1_0 where oe1_0.id in (?,?,?) for no key update
select oie1_0.id,oie1_0.product_code,oie1_0.quantity,oie1_0.order_id from order_items oie1_0 where oie1_0.order_id in (?,?,?) order by 1
