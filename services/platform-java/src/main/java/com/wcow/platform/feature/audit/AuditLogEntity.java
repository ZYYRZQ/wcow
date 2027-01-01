package com.wcow.platform.feature.audit;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.OffsetDateTime;

/**
 * 审计日志实体，对应数据库表 {@code audit_logs}。
 *
 * <p>detail 列使用 PostgreSQL jsonb 类型，通过 {@link AuditDetailTypeHandler} 写入与读取。
 */
@TableName(value = "audit_logs", autoResultMap = true)
public class AuditLogEntity {

  /** 审计记录 id，自增主键。 */
  @TableId(type = IdType.AUTO)
  private Long id;

  /** 链路追踪 id，32 位去连字符 UUID。 */
  private String traceId;

  /** 所属任务 id，非任务级操作为 null。 */
  private Long taskId;

  /** 所属项目 id，平台级操作为 null。 */
  private Long projectId;

  /** 操作者类型：0 用户，1 Agent，2 系统。 */
  private Integer actorType;

  /** 操作者 id。 */
  private Long actorId;

  /** 动作标识。 */
  private String action;

  /** 被调用工具名，非工具调用为 null。 */
  private String tool;

  /** 密钥占位符或密钥名，未使用密钥为 null。 */
  private String placeholder;

  /** 授权来源，无授权来源为 null。 */
  private String authSource;

  /** 操作结果：0 成功，1 失败，2 拒绝。 */
  private Integer result;

  /** 脱敏详情 JSON 对象。 */
  @TableField(typeHandler = AuditDetailTypeHandler.class)
  private String detail;

  /** 记录时间。 */
  private OffsetDateTime created;

  /**
   * 获取审计记录 id。
   *
   * @return 审计记录 id
   */
  public Long getId() {
    return id;
  }

  /**
   * 设置审计记录 id。
   *
   * @param id 审计记录 id
   */
  public void setId(Long id) {
    this.id = id;
  }

  /**
   * 获取链路追踪 id。
   *
   * @return traceId
   */
  public String getTraceId() {
    return traceId;
  }

  /**
   * 设置链路追踪 id。
   *
   * @param traceId traceId
   */
  public void setTraceId(String traceId) {
    this.traceId = traceId;
  }

  /**
   * 获取任务 id。
   *
   * @return 任务 id
   */
  public Long getTaskId() {
    return taskId;
  }

  /**
   * 设置任务 id。
   *
   * @param taskId 任务 id
   */
  public void setTaskId(Long taskId) {
    this.taskId = taskId;
  }

  /**
   * 获取项目 id。
   *
   * @return 项目 id
   */
  public Long getProjectId() {
    return projectId;
  }

  /**
   * 设置项目 id。
   *
   * @param projectId 项目 id
   */
  public void setProjectId(Long projectId) {
    this.projectId = projectId;
  }

  /**
   * 获取操作者类型。
   *
   * @return 操作者类型
   */
  public Integer getActorType() {
    return actorType;
  }

  /**
   * 设置操作者类型。
   *
   * @param actorType 操作者类型
   */
  public void setActorType(Integer actorType) {
    this.actorType = actorType;
  }

  /**
   * 获取操作者 id。
   *
   * @return 操作者 id
   */
  public Long getActorId() {
    return actorId;
  }

  /**
   * 设置操作者 id。
   *
   * @param actorId 操作者 id
   */
  public void setActorId(Long actorId) {
    this.actorId = actorId;
  }

  /**
   * 获取动作标识。
   *
   * @return 动作标识
   */
  public String getAction() {
    return action;
  }

  /**
   * 设置动作标识。
   *
   * @param action 动作标识
   */
  public void setAction(String action) {
    this.action = action;
  }

  /**
   * 获取工具名。
   *
   * @return 工具名
   */
  public String getTool() {
    return tool;
  }

  /**
   * 设置工具名。
   *
   * @param tool 工具名
   */
  public void setTool(String tool) {
    this.tool = tool;
  }

  /**
   * 获取密钥占位符。
   *
   * @return 密钥占位符
   */
  public String getPlaceholder() {
    return placeholder;
  }

  /**
   * 设置密钥占位符。
   *
   * @param placeholder 密钥占位符
   */
  public void setPlaceholder(String placeholder) {
    this.placeholder = placeholder;
  }

  /**
   * 获取授权来源。
   *
   * @return 授权来源
   */
  public String getAuthSource() {
    return authSource;
  }

  /**
   * 设置授权来源。
   *
   * @param authSource 授权来源
   */
  public void setAuthSource(String authSource) {
    this.authSource = authSource;
  }

  /**
   * 获取操作结果。
   *
   * @return 操作结果
   */
  public Integer getResult() {
    return result;
  }

  /**
   * 设置操作结果。
   *
   * @param result 操作结果
   */
  public void setResult(Integer result) {
    this.result = result;
  }

  /**
   * 获取脱敏详情 JSON。
   *
   * @return detail JSON 字符串
   */
  public String getDetail() {
    return detail;
  }

  /**
   * 设置脱敏详情 JSON。
   *
   * @param detail detail JSON 字符串
   */
  public void setDetail(String detail) {
    this.detail = detail;
  }

  /**
   * 获取记录时间。
   *
   * @return 记录时间
   */
  public OffsetDateTime getCreated() {
    return created;
  }

  /**
   * 设置记录时间。
   *
   * @param created 记录时间
   */
  public void setCreated(OffsetDateTime created) {
    this.created = created;
  }
}
