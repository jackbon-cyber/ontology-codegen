package com.example.border.ontology.generator.action;

/**
 * Action 治理四张表的建表语句（DDL）。
 *
 * <p>这四张表是<b>平台自身的记录表</b> —— 它们记录「谁在什么时候做了什么」，
 * 不是本体声明的业务对象，因此不由 {@code EntityTemplate} 产出：
 *
 * <ul>
 *   <li>{@code pending_action} —— 后续待办（待执行的 Action）；
 *   <li>{@code approval_request} —— 审批单（需人工批准的 Action）；
 *   <li>{@code action_audit} —— 审计留痕；
 *   <li>{@code idempotency_record} —— 幂等记录。
 * </ul>
 *
 * <p><b>待办与审批单必须是两张表</b>（openspec §7.7）：待办是「后续待执行」，
 * 审批单是「需人工批准」—— 两种语义混在一张表里，查询时无法区分
 * 「这条要执行」与「这条要审批」。因此 {@code pending_action} 里没有
 * {@code approved_by} 这一列，审批单里也没有 {@code source_action}。
 *
 * <p><b>{@code idempotency_record} 的主键列名是一处刻意的偏离</b>：
 * 业务字段名按简报固定为 {@code key}，但 {@code KEY} 是 H2 / MySQL 的<b>保留字</b> ——
 * 不加引号会让建表与后续 SQL 全部失败。因此物理列名为 {@code idempotency_key}，
 * Java 侧的字段名仍是 {@code key}。
 */
public final class ActionGovernanceSchema {

  private ActionGovernanceSchema() {}

  /** 待办表名。 */
  public static final String PENDING_ACTION_TABLE = "pending_action";

  /** 审批单表名。 */
  public static final String APPROVAL_REQUEST_TABLE = "approval_request";

  /** 审计表名。 */
  public static final String ACTION_AUDIT_TABLE = "action_audit";

  /** 幂等记录表名。 */
  public static final String IDEMPOTENCY_RECORD_TABLE = "idempotency_record";

  /** 提案表名 —— 提案—审批通道的落库位置。 */
  public static final String ACTION_PROPOSAL_TABLE = "action_proposal";

  /**
   * 治理四张表 + 提案表的建表语句。
   *
   * <p>用 {@code CREATE TABLE IF NOT EXISTS} —— 迁移脚本可能被重复执行，
   * 而重复执行不应报错（也不应清空已有数据）。
   */
  public static final String DDL =
      """
      CREATE TABLE IF NOT EXISTS pending_action (
        id VARCHAR(64) PRIMARY KEY,
        source_action VARCHAR(128) NOT NULL,
        target_object_type VARCHAR(128),
        target_key VARCHAR(256),
        action_id VARCHAR(128) NOT NULL,
        params_json CLOB,
        status VARCHAR(32) NOT NULL,
        created_at TIMESTAMP
      );

      CREATE TABLE IF NOT EXISTS approval_request (
        id VARCHAR(64) PRIMARY KEY,
        action_id VARCHAR(128) NOT NULL,
        params_json CLOB,
        requested_by VARCHAR(128),
        approved_by VARCHAR(128),
        status VARCHAR(32) NOT NULL,
        requested_at TIMESTAMP,
        decided_at TIMESTAMP
      );

      CREATE TABLE IF NOT EXISTS action_proposal (
        id VARCHAR(64) PRIMARY KEY,
        action_id VARCHAR(128) NOT NULL,
        params_json CLOB,
        requested_by VARCHAR(128),
        approved_by VARCHAR(128),
        status VARCHAR(32) NOT NULL,
        requested_at TIMESTAMP,
        decided_at TIMESTAMP
      );

      CREATE TABLE IF NOT EXISTS action_audit (
        id VARCHAR(64) PRIMARY KEY,
        action_id VARCHAR(128) NOT NULL,
        target_object_type VARCHAR(128),
        target_key VARCHAR(256),
        operator VARCHAR(128),
        approved_by VARCHAR(128),
        executed_at TIMESTAMP,
        log_fields_json CLOB,
        before_json CLOB,
        after_json CLOB
      );

      CREATE TABLE IF NOT EXISTS idempotency_record (
        id VARCHAR(64) PRIMARY KEY,
        idempotency_key VARCHAR(256) NOT NULL UNIQUE,
        action_id VARCHAR(128) NOT NULL,
        request_hash VARCHAR(64) NOT NULL,
        result_json CLOB,
        created_at TIMESTAMP
      );
      """;
}
