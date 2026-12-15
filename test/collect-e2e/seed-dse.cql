-- Test data for the DSE node (data centre dc1): a table with a DSE Search index and a table with a clustering column.
CREATE KEYSPACE shop WITH replication = {'class':'NetworkTopologyStrategy','dc1':1};
CREATE TABLE shop.products (id int PRIMARY KEY, name text, secretname text);
INSERT INTO shop.products (id,name,secretname) VALUES (1,'widget','customer-alice');
INSERT INTO shop.products (id,name,secretname) VALUES (2,'gadget','customer-bob');
CREATE TABLE shop.orders (customer text, ts timeuuid, total int, PRIMARY KEY (customer, ts));
INSERT INTO shop.orders (customer,ts,total) VALUES ('customer-alice', now(), 10);
CREATE SEARCH INDEX ON shop.products;
