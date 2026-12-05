CREATE TABLE shop_quote_snapshots (
 source_id VARCHAR(60) NOT NULL, product_id BIGINT NOT NULL, store_id BIGINT NOT NULL,
 snapshot_started TIMESTAMP(6) NOT NULL,
 PRIMARY KEY(source_id,product_id,store_id), FOREIGN KEY(source_id) REFERENCES data_sources(id),
 FOREIGN KEY(product_id) REFERENCES products(id), FOREIGN KEY(store_id) REFERENCES stores(id)
);
