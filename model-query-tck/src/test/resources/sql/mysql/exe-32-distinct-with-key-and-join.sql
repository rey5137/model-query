select distinct count(distinct oe1_0.id) from orders oe1_0 left join order_items i1_0 on oe1_0.id=i1_0.order_id where oe1_0.id<=?
