select oie1_0.id from order_items oie1_0 right join orders o1_0 on o1_0.id=oie1_0.order_id where o1_0.id<=? and (oie1_0.id is not null) order by 1 fetch first ? rows only
select oie1_0.id from order_items oie1_0 right join orders o1_0 on o1_0.id=oie1_0.order_id where o1_0.id<=? and (oie1_0.id is not null) and (oie1_0.id>? or oie1_0.id is null) order by 1 fetch first ? rows only
