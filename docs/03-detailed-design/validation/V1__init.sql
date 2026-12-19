-- MSHD 2.0 第1迭代建表脚本（Flyway V1__init.sql），MySQL 8.0
SET NAMES utf8mb4;

CREATE TABLE account (
  account_id    BIGINT       NOT NULL AUTO_INCREMENT,
  username      VARCHAR(50)  NOT NULL,
  password_hash VARCHAR(100) NOT NULL COMMENT '人员为BCrypt，外部系统为访问密钥的SHA-256',
  account_type  VARCHAR(20)  NOT NULL COMMENT 'STAFF或SYSTEM',
  status        VARCHAR(20)  NOT NULL COMMENT '启用、停用',
  last_login_at DATETIME     NULL,
  PRIMARY KEY (account_id),
  UNIQUE KEY uk_account_username (username),
  KEY idx_account_key (account_type, password_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账户';

CREATE TABLE role (
  role_id   BIGINT      NOT NULL AUTO_INCREMENT,
  role_code VARCHAR(50) NOT NULL,
  role_name VARCHAR(50) NOT NULL,
  PRIMARY KEY (role_id),
  UNIQUE KEY uk_role_code (role_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色';

CREATE TABLE account_role (
  account_id BIGINT NOT NULL,
  role_id    BIGINT NOT NULL,
  PRIMARY KEY (account_id, role_id),
  CONSTRAINT fk_ar_account FOREIGN KEY (account_id) REFERENCES account (account_id),
  CONSTRAINT fk_ar_role    FOREIGN KEY (role_id)    REFERENCES role (role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='账户角色';

CREATE TABLE role_permission (
  role_id   BIGINT      NOT NULL,
  perm_code VARCHAR(50) NOT NULL,
  PRIMARY KEY (role_id, perm_code),
  CONSTRAINT fk_rp_role FOREIGN KEY (role_id) REFERENCES role (role_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='角色权限';

CREATE TABLE data_scope (
  scope_id      BIGINT      NOT NULL AUTO_INCREMENT,
  account_id    BIGINT      NOT NULL,
  event_id      BIGINT      NULL,
  region_prefix VARCHAR(12) NULL COMMENT '与event_id都为空表示不限范围',
  effective_at  DATETIME    NOT NULL,
  expired_at    DATETIME    NULL,
  PRIMARY KEY (scope_id),
  KEY idx_scope_account (account_id),
  CONSTRAINT fk_scope_account FOREIGN KEY (account_id) REFERENCES account (account_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='数据范围';

CREATE TABLE dict_version (
  dict_version_id BIGINT      NOT NULL AUTO_INCREMENT COMMENT '全局递增，代表发布后的整套字典',
  dict_type       VARCHAR(20) NOT NULL COMMENT 'REGION、SOURCE、CARRIER、DISASTER_TYPE、INDICATOR、LEVEL',
  version_no      INT         NOT NULL,
  status          VARCHAR(20) NOT NULL COMMENT '草稿、已发布、失败',
  effective_at    DATETIME    NOT NULL,
  published_by    BIGINT      NULL,
  PRIMARY KEY (dict_version_id),
  UNIQUE KEY uk_dict_type_no (dict_type, version_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='字典版本';

CREATE TABLE region_dict (
  region_code  CHAR(12)     NOT NULL,
  from_version BIGINT       NOT NULL,
  province     VARCHAR(50)  NOT NULL,
  city         VARCHAR(50)  NOT NULL,
  county       VARCHAR(50)  NOT NULL,
  town         VARCHAR(50)  NOT NULL,
  village      VARCHAR(100) NOT NULL,
  to_version   BIGINT       NULL,
  PRIMARY KEY (region_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地区字典';

CREATE TABLE source_dict (
  source_code  CHAR(3)      NOT NULL,
  from_version BIGINT       NOT NULL,
  major_name   VARCHAR(50)  NOT NULL,
  minor_name   VARCHAR(100) NOT NULL,
  to_version   BIGINT       NULL,
  PRIMARY KEY (source_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='来源字典';

CREATE TABLE carrier_dict (
  carrier_code CHAR(1)      NOT NULL,
  from_version BIGINT       NOT NULL,
  name         VARCHAR(20)  NOT NULL,
  allowed_ext  VARCHAR(100) NULL COMMENT '逗号分隔；为空表示不限',
  to_version   BIGINT       NULL,
  PRIMARY KEY (carrier_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='载体字典';

CREATE TABLE disaster_type_dict (
  type_code    CHAR(3)      NOT NULL,
  from_version BIGINT       NOT NULL,
  major_name   VARCHAR(50)  NOT NULL,
  minor_name   VARCHAR(100) NOT NULL,
  to_version   BIGINT       NULL,
  PRIMARY KEY (type_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='灾情类别字典';

CREATE TABLE indicator_dict (
  major_code     CHAR(1)      NOT NULL,
  indicator_code CHAR(3)      NOT NULL,
  from_version   BIGINT       NOT NULL,
  name           VARCHAR(50)  NOT NULL,
  value_type     VARCHAR(20)  NOT NULL COMMENT 'COUNT、DECIMAL、MAGNITUDE、INTENSITY、LEVEL、TEXT、DATETIME',
  allowed_units  VARCHAR(100) NULL COMMENT '单位:系数，逗号分隔，第一个为基准单位',
  to_version     BIGINT       NULL,
  PRIMARY KEY (major_code, indicator_code, from_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标字典';

CREATE TABLE retention_policy (
  policy_id    BIGINT      NOT NULL AUTO_INCREMENT,
  window_days  INT         NOT NULL,
  status       VARCHAR(20) NOT NULL COMMENT '生效、停用',
  effective_at DATETIME    NOT NULL,
  created_by   BIGINT      NOT NULL,
  PRIMARY KEY (policy_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='时效策略';

CREATE TABLE earthquake_event (
  event_id          BIGINT       NOT NULL AUTO_INCREMENT,
  quake_code        CHAR(26)     NOT NULL,
  region_code       CHAR(12)     NOT NULL,
  occurred_at       DATETIME     NOT NULL,
  longitude         DECIMAL(9,6) NULL,
  latitude          DECIMAL(9,6) NULL,
  coordinate_source VARCHAR(50)  NULL,
  PRIMARY KEY (event_id),
  UNIQUE KEY uk_event_quake (quake_code),
  KEY idx_event_region (region_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='地震事件';

CREATE TABLE disaster_record (
  record_id          BIGINT   NOT NULL AUTO_INCREMENT,
  business_code      CHAR(36) NOT NULL,
  event_id           BIGINT   NOT NULL,
  source_code        CHAR(3)  NOT NULL,
  carrier_code       CHAR(1)  NOT NULL,
  disaster_type_code CHAR(3)  NOT NULL,
  indicator_code     CHAR(3)  NOT NULL,
  current_version_id BIGINT   NULL,
  PRIMARY KEY (record_id),
  UNIQUE KEY uk_record_code (business_code),
  KEY idx_record_event (event_id),
  KEY idx_record_class (source_code, disaster_type_code, indicator_code),
  CONSTRAINT fk_record_event FOREIGN KEY (event_id) REFERENCES earthquake_event (event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='灾情记录';

CREATE TABLE record_version (
  version_id      BIGINT        NOT NULL AUTO_INCREMENT,
  record_id       BIGINT        NOT NULL,
  version_no      INT           NOT NULL,
  change_type     VARCHAR(20)   NOT NULL COMMENT '报送、补正、纠错',
  indicator_value VARCHAR(255)  NULL,
  value_num       DECIMAL(18,4) NULL,
  unit            VARCHAR(20)   NULL,
  raw_description TEXT          NULL,
  observed_at     DATETIME      NULL,
  reported_at     DATETIME      NULL,
  received_at     DATETIME      NOT NULL,
  effective_at    DATETIME      NOT NULL,
  effective_basis VARCHAR(20)   NOT NULL COMMENT '观测、上报、接收',
  quality_status  VARCHAR(20)   NOT NULL COMMENT '有效、待校核',
  archive_state   VARCHAR(20)   NOT NULL COMMENT '实时、已归档',
  archived_at     DATETIME      NULL,
  dict_version_id BIGINT        NOT NULL,
  operator_id     BIGINT        NULL,
  change_reason   VARCHAR(255)  NULL,
  PRIMARY KEY (version_id),
  UNIQUE KEY uk_version_no (record_id, version_no),
  KEY idx_version_effective (effective_at),
  CONSTRAINT fk_version_record FOREIGN KEY (record_id) REFERENCES disaster_record (record_id),
  CONSTRAINT fk_version_dict FOREIGN KEY (dict_version_id) REFERENCES dict_version (dict_version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='记录版本';

CREATE TABLE ingest_request (
  ingest_id     BIGINT      NOT NULL AUTO_INCREMENT,
  provider_id   BIGINT      NOT NULL,
  request_no    VARCHAR(64) NOT NULL,
  content_hash  CHAR(64)    NOT NULL,
  channel       VARCHAR(20) NOT NULL COMMENT 'API、EXCEL、DB',
  status        VARCHAR(20) NOT NULL COMMENT '已受理、处理中、已完成',
  total_count   INT         NOT NULL,
  success_count INT         NOT NULL DEFAULT 0,
  failed_count  INT         NOT NULL DEFAULT 0,
  received_at   DATETIME    NOT NULL,
  finished_at   DATETIME    NULL,
  PRIMARY KEY (ingest_id),
  UNIQUE KEY uk_ingest_req (provider_id, request_no),
  KEY idx_ingest_status (status, received_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接入请求';

CREATE TABLE ingest_item (
  item_id       BIGINT       NOT NULL AUTO_INCREMENT,
  ingest_id     BIGINT       NOT NULL,
  line_no       INT          NOT NULL,
  raw_code      VARCHAR(64)  NULL,
  raw_payload   TEXT         NOT NULL,
  result        VARCHAR(20)  NOT NULL COMMENT '待处理、成功、待校核、失败',
  error_segment VARCHAR(20)  NULL,
  error_reason  VARCHAR(255) NULL,
  handle_state  VARCHAR(20)  NULL COMMENT '迭代2补正使用',
  version_id    BIGINT       NULL,
  PRIMARY KEY (item_id),
  UNIQUE KEY uk_item_line (ingest_id, line_no),
  KEY idx_item_result (result, ingest_id),
  CONSTRAINT fk_item_ingest FOREIGN KEY (ingest_id) REFERENCES ingest_request (ingest_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='接入明细及异常队列';

CREATE TABLE output_request (
  output_id    BIGINT       NOT NULL AUTO_INCREMENT,
  requester_id BIGINT       NOT NULL,
  request_no   VARCHAR(64)  NOT NULL,
  params_hash  CHAR(64)     NOT NULL,
  filter_json  JSON         NOT NULL,
  snapshot_at  DATETIME     NOT NULL,
  receiver     VARCHAR(100) NOT NULL,
  total_count  INT          NOT NULL DEFAULT 0,
  status       VARCHAR(20)  NOT NULL COMMENT '生成中、已就绪、已完成',
  PRIMARY KEY (output_id),
  UNIQUE KEY uk_output_req (requester_id, request_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='输出请求';

CREATE TABLE output_batch (
  batch_id     BIGINT       NOT NULL AUTO_INCREMENT,
  output_id    BIGINT       NOT NULL,
  batch_no     INT          NOT NULL,
  record_count INT          NOT NULL,
  send_status  VARCHAR(20)  NOT NULL COMMENT '待发送、已发送、已确认、失败',
  sent_at      DATETIME     NULL,
  ack_at       DATETIME     NULL,
  error_reason VARCHAR(255) NULL,
  PRIMARY KEY (batch_id),
  UNIQUE KEY uk_batch_no (output_id, batch_no),
  CONSTRAINT fk_batch_output FOREIGN KEY (output_id) REFERENCES output_request (output_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='输出批次';

CREATE TABLE output_item (
  output_id  BIGINT NOT NULL,
  version_id BIGINT NOT NULL,
  batch_id   BIGINT NULL,
  PRIMARY KEY (output_id, version_id),
  KEY idx_oi_batch (output_id, batch_id),
  CONSTRAINT fk_oi_output  FOREIGN KEY (output_id)  REFERENCES output_request (output_id),
  CONSTRAINT fk_oi_version FOREIGN KEY (version_id) REFERENCES record_version (version_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='输出快照明细';
