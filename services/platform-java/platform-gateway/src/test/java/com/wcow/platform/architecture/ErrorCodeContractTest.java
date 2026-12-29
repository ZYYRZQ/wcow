package com.wcow.platform.architecture;

import com.wcow.platform.common.error.ErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * 错误码契约测试。
 *
 * <p>校验 Java 枚举 {@link ErrorCode} 中的错误码集合与 contracts/common/error.schema.json 中定义的 code 枚举完全一致。
 */
class ErrorCodeContractTest {

  /**
   * 读取契约 schema 并比对错误码枚举集合。
   *
   * @throws Exception 读取或解析契约文件失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void errorCodeNamesMatchContract() throws Exception {
    // 契约目录通过系统属性注入，默认回退到相对路径
    Path contractsDir = Path.of(System.getProperty("wcow.contracts.dir", "../../contracts"));
    Map<String, Object> schema =
        JsonMapper.builder()
            .build()
            .readValue(
                Files.readString(contractsDir.resolve("common/error.schema.json")), Map.class);
    // 逐层定位 properties.code.enum 中的错误码列表
    Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
    Map<String, Object> code = (Map<String, Object>) properties.get("code");
    List<String> enumValues = (List<String>) code.get("enum");
    Set<String> contractCodes = Set.copyOf(enumValues);
    Set<String> javaCodes =
        Arrays.stream(ErrorCode.values()).map(ErrorCode::getCode).collect(Collectors.toSet());
    Assertions.assertEquals(contractCodes, javaCodes);
  }
}
