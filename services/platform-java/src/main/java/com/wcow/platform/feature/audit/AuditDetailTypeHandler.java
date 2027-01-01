package com.wcow.platform.feature.audit;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import org.apache.ibatis.type.BaseTypeHandler;
import org.apache.ibatis.type.JdbcType;
import org.postgresql.util.PGobject;

/**
 * 审计详情 JSONB 类型处理器。
 *
 * <p>写入时把 detail 字符串包装为 PostgreSQL jsonb 类型对象，读取时返回原始 JSON 字符串。
 */
public class AuditDetailTypeHandler extends BaseTypeHandler<String> {

  /**
   * 写入非空 JSONB 参数。
   *
   * @param ps 预编译语句
   * @param index 参数下标
   * @param parameter detail JSON 字符串
   * @param jdbcType JDBC 类型
   * @throws SQLException 构造 PGobject 或写入参数失败
   */
  @Override
  public void setNonNullParameter(
      PreparedStatement ps, int index, String parameter, JdbcType jdbcType) throws SQLException {
    PGobject jsonObject = new PGobject();
    jsonObject.setType("jsonb");
    jsonObject.setValue(parameter);
    ps.setObject(index, jsonObject);
  }

  /**
   * 按列名读取 JSONB 字符串。
   *
   * @param rs 结果集
   * @param columnName 列名
   * @return detail JSON 字符串
   * @throws SQLException 读取失败
   */
  @Override
  public String getNullableResult(ResultSet rs, String columnName) throws SQLException {
    return rs.getString(columnName);
  }

  /**
   * 按列下标读取 JSONB 字符串。
   *
   * @param rs 结果集
   * @param columnIndex 列下标
   * @return detail JSON 字符串
   * @throws SQLException 读取失败
   */
  @Override
  public String getNullableResult(ResultSet rs, int columnIndex) throws SQLException {
    return rs.getString(columnIndex);
  }

  /**
   * 按存储过程输出参数下标读取 JSONB 字符串。
   *
   * @param cs 可调用语句
   * @param columnIndex 参数下标
   * @return detail JSON 字符串
   * @throws SQLException 读取失败
   */
  @Override
  public String getNullableResult(CallableStatement cs, int columnIndex) throws SQLException {
    return cs.getString(columnIndex);
  }
}
