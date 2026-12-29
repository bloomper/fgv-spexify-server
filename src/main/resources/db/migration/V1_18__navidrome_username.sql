-- The name Navidrome knows a user by, which never changes: a user's ratings, likes, playlists and plays there stay theirs
-- when their address in Keycloak, and so their username, does. Those who are already there keep the name they have.
-- A username is null when someone else's account has it now and its owner's new one is not known yet.
ALTER TABLE app_user
    MODIFY username VARCHAR(255) NULL,
    ADD COLUMN navidrome_username VARCHAR(255) NULL AFTER username;
UPDATE app_user
SET navidrome_username = username;
ALTER TABLE app_user MODIFY navidrome_username VARCHAR(255) NOT NULL, ADD CONSTRAINT uk_app_user_navidrome_username UNIQUE (navidrome_username);

-- Usernames a user had before, which their apps may still log in with.
CREATE TABLE app_user_former_username
(
    user_id  BIGINT       NOT NULL,
    username VARCHAR(255) NOT NULL,
    PRIMARY KEY (user_id, username),
    CONSTRAINT fk_app_user_former_username_user FOREIGN KEY (user_id) REFERENCES app_user (id) ON DELETE CASCADE,
    INDEX idx_app_user_former_username (username)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_0900_ai_ci;
