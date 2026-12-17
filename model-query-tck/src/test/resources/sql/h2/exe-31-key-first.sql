select oe1_0.id from orders oe1_0 order by 1 offset ? rows fetch first ? rows only
select oe1_0.id,c1_0.name from orders oe1_0 left join customers c1_0 on c1_0.id=oe1_0.customer_id where oe1_0.id in (?,?,?,?,?) order by 1
