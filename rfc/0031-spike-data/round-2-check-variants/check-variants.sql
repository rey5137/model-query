\set ON_ERROR_STOP 1
create table sku (id bigint primary key, code varchar(100) not null, label varchar(100) not null);
insert into sku select g, 'SKU-'||(100000+g), 'Product '||g from generate_series(1,100000) g;
create unique index uk_sku_code on sku(code);
create table line (id bigint primary key, sku_code varchar(100) not null, sku_id bigint not null);
insert into line select g, 'SKU-'||(100000+1+mod(g-1,100000)), 1+mod(g-1,100000) from generate_series(1,387652) g;
analyze;
create function bench(q text, n int default 15) returns numeric language plpgsql as $$
declare t timestamptz; ms numeric[] := '{}'; r record;
begin
  for i in 1..3 loop execute q; end loop;
  for i in 1..n loop t := clock_timestamp(); execute q; ms := ms || (extract(epoch from clock_timestamp()-t)*1000)::numeric; end loop;
  return round((select percentile_cont(0.5) within group (order by x) from unnest(ms) x)::numeric, 2);
end $$;
vacuum analyze sku; vacuum analyze line;
select datcollate, datlocprovider from pg_database where datname=current_database();
create table q(name text, sql text);
insert into q values
 ('payload count', 'select count(*) from line l join sku s on s.code=l.sku_code'),
 ('A current', 'select exists(select 1 from sku where code is not null group by code having count(1)>1)'),
 ('B count distinct', 'select (select count(distinct code) from sku) <> (select count(code) from sku)'),
 ('F group-having collate C', 'select exists(select 1 from sku where code is not null group by code collate "C" having count(1)>1)'),
 ('G count distinct collate C', 'select (select count(distinct code collate "C") from sku) <> (select count(code) from sku)');
select name, bench(sql) ms from q;
set enable_indexonlyscan=off; set enable_indexscan=off; set enable_bitmapscan=off; set enable_sort=off;
select 'A forced hashagg' name, bench('select exists(select 1 from sku where code is not null group by code having count(1)>1)') ms;
