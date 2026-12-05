ALTER TABLE users ADD COLUMN guest BOOLEAN NOT NULL DEFAULT FALSE;
CREATE TABLE guest_sessions (
 token_hash CHAR(64) PRIMARY KEY,
 user_id BIGINT NOT NULL,
 expires_at TIMESTAMP NOT NULL,
 FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
 INDEX guest_user_idx (user_id)
);

CREATE TABLE shopping_preferences (list_id BIGINT PRIMARY KEY, latitude DOUBLE NOT NULL, longitude DOUBLE NOT NULL, radius DOUBLE NOT NULL, location_label VARCHAR(200) NOT NULL, chains TEXT NOT NULL, ranking VARCHAR(16) NOT NULL, FOREIGN KEY (list_id) REFERENCES shopping_lists(id) ON DELETE CASCADE);
