-- =============================================================
-- 在线 AI 协作白板 - 数据库初始化脚本
-- 适用于 MySQL 8.0+
-- 用法: mysql -uroot -p < db/init.sql
-- Docker 首次启动时由 /docker-entrypoint-initdb.d 自动执行
-- =============================================================

CREATE DATABASE IF NOT EXISTS whiteboard_db
  DEFAULT CHARACTER SET utf8mb4
  COLLATE utf8mb4_unicode_ci;

USE whiteboard_db;

-- ------------------------------------------------------------
-- 用户表
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS users (
  user_id       BIGINT       NOT NULL AUTO_INCREMENT,
  username      VARCHAR(50)  NOT NULL,
  password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt 哈希，禁止明文',
  email         VARCHAR(100) DEFAULT NULL,
  created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (user_id),
  UNIQUE KEY uk_users_username (username)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ------------------------------------------------------------
-- 白板表
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS whiteboards (
  board_id   VARCHAR(36)  NOT NULL COMMENT 'UUID',
  title      VARCHAR(255) NOT NULL DEFAULT '未命名白板',
  owner_id   BIGINT       DEFAULT NULL COMMENT '所有者用户ID（历史数据可为空，首次访问时被认领）',
  content    JSON         DEFAULT NULL COMMENT 'Fabric.js 画布 JSON',
  created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (board_id),
  KEY idx_whiteboards_owner (owner_id),
  CONSTRAINT fk_whiteboards_owner FOREIGN KEY (owner_id)
    REFERENCES users (user_id) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ------------------------------------------------------------
-- 白板成员表（owner / editor / viewer）
-- ------------------------------------------------------------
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

-- ------------------------------------------------------------
-- 分享表（带角色与有效期）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS whiteboard_shares (
  share_id   VARCHAR(36) NOT NULL,
  board_id   VARCHAR(36) NOT NULL,
  role       VARCHAR(20) NOT NULL DEFAULT 'viewer' COMMENT 'viewer/editor',
  created_by BIGINT      DEFAULT NULL,
  created_at DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  expires_at DATETIME    DEFAULT NULL COMMENT 'NULL=永久有效',
  revoked    TINYINT(1)  NOT NULL DEFAULT 0,
  PRIMARY KEY (share_id),
  KEY idx_shares_board (board_id),
  CONSTRAINT fk_shares_board FOREIGN KEY (board_id)
    REFERENCES whiteboards (board_id) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ------------------------------------------------------------
-- 旧表迁移（仅当表已存在且缺少新列时执行，幂等）
-- ------------------------------------------------------------
SET @exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA='whiteboard_db' AND TABLE_NAME='whiteboards' AND COLUMN_NAME='owner_id');
SET @sql := IF(@exists=0, 'ALTER TABLE whiteboards ADD COLUMN owner_id BIGINT DEFAULT NULL, ADD COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP, ADD KEY idx_whiteboards_owner (owner_id)', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;

SET @exists := (SELECT COUNT(*) FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA='whiteboard_db' AND TABLE_NAME='whiteboard_shares' AND COLUMN_NAME='role');
SET @sql := IF(@exists=0, 'ALTER TABLE whiteboard_shares ADD COLUMN role VARCHAR(20) NOT NULL DEFAULT ''viewer'', ADD COLUMN created_by BIGINT DEFAULT NULL, ADD COLUMN expires_at DATETIME DEFAULT NULL, ADD COLUMN revoked TINYINT(1) NOT NULL DEFAULT 0', 'SELECT 1');
PREPARE stmt FROM @sql; EXECUTE stmt; DEALLOCATE PREPARE stmt;
