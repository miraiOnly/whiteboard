CREATE TABLE IF NOT EXISTS users (
  user_id       BIGINT       NOT NULL AUTO_INCREMENT,
  username      VARCHAR(50)  NOT NULL,
  password_hash VARCHAR(100) NOT NULL,
  email         VARCHAR(100) DEFAULT NULL,
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (user_id),
  UNIQUE KEY uk_users_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS whiteboards (
  board_id   VARCHAR(36)  NOT NULL,
  title      VARCHAR(255) NOT NULL DEFAULT '未命名白板',
  owner_id   BIGINT       DEFAULT NULL,
  content    JSON         DEFAULT NULL,
  created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (board_id),
  KEY idx_whiteboards_owner (owner_id),
  CONSTRAINT fk_whiteboards_owner FOREIGN KEY (owner_id)
    REFERENCES users (user_id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS whiteboard_members (
  id         BIGINT      NOT NULL AUTO_INCREMENT,
  board_id   VARCHAR(36) NOT NULL,
  user_id    BIGINT      NOT NULL,
  role       VARCHAR(20) NOT NULL DEFAULT 'viewer',
  created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (id),
  UNIQUE KEY uk_members_board_user (board_id, user_id),
  KEY idx_members_user (user_id),
  CONSTRAINT fk_members_board FOREIGN KEY (board_id)
    REFERENCES whiteboards (board_id) ON DELETE CASCADE,
  CONSTRAINT fk_members_user FOREIGN KEY (user_id)
    REFERENCES users (user_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS whiteboard_shares (
  share_id   VARCHAR(36) NOT NULL,
  board_id   VARCHAR(36) NOT NULL,
  role       VARCHAR(20) NOT NULL DEFAULT 'viewer',
  created_by BIGINT      DEFAULT NULL,
  created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  expires_at DATETIME    DEFAULT NULL,
  revoked    TINYINT(1)  NOT NULL DEFAULT 0,
  PRIMARY KEY (share_id),
  KEY idx_shares_board (board_id),
  CONSTRAINT fk_shares_board FOREIGN KEY (board_id)
    REFERENCES whiteboards (board_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
