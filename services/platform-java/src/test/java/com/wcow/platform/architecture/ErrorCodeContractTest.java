package com.wcow.platform.architecture;

import com.wcow.platform.common.error.ErrorCode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * 错误码契约测试。
 *
 * <p>校验 Java 枚举 {@link ErrorCode} 与 contracts/common/error.schema.json、
 * contracts/common/problem.schema.json 的 code 枚举以及 contracts.py 中的 ERROR_CODES 三方一致。
 */
class ErrorCodeContractTest {

  /**
   * 读取契约 schema 与 Python 错误码表并三方比对错误码集合、状态码与可重试标识。
   *
   * @throws Exception 读取或解析契约文件失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void errorCodeNamesMatchContract() throws Exception {
    // 契约目录通过系统属性注入，默认回退到相对路径
    Path contractsDir = Path.of(System.getProperty("wcow.contracts.dir", "../../contracts"));
    JsonMapper mapper = JsonMapper.builder().build();
    Map<String, Object> errorSchema =
        mapper.readValue(
            Files.readString(contractsDir.resolve("common/error.schema.json")), Map.class);
    Map<String, Object> problemSchema =
        mapper.readValue(
            Files.readString(contractsDir.resolve("common/problem.schema.json")), Map.class);
    Set<String> javaCodes =
        Arrays.stream(ErrorCode.values()).map(ErrorCode::getCode).collect(Collectors.toSet());
    Assertions.assertEquals(codeEnum(errorSchema), javaCodes);
    Assertions.assertEquals(codeEnum(problemSchema), javaCodes);

    Path contractsPy =
        contractsDir.getParent().resolve("tools/repo-tools/src/wcow_tools/contracts.py");
    String source = Files.readString(contractsPy);
    int start = source.indexOf("ERROR_CODES");
    Assertions.assertTrue(start >= 0);
    int bodyStart = source.indexOf('{', start);
    int bodyEnd = source.indexOf('}', bodyStart);
    String block = source.substring(bodyStart, bodyEnd);
    Matcher matcher =
        Pattern.compile("\"([A-Z][A-Z0-9_]*)\":\\s*\\((\\d+),\\s*(True|False)\\)").matcher(block);
    Map<String, String> pythonCodes = new HashMap<>();
    while (matcher.find()) {
      pythonCodes.put(matcher.group(1), matcher.group(2) + ":" + matcher.group(3));
    }
    Assertions.assertEquals(
        javaCodes, Set.copyOf(pythonCodes.keySet()), "contracts.py ERROR_CODES 与枚举不一致");
    for (ErrorCode code : ErrorCode.values()) {
      String expected = code.getHttpStatus() + ":" + (code.isRetryable() ? "True" : "False");
      Assertions.assertEquals(expected, pythonCodes.get(code.getCode()), code.getCode());
    }
  }

  /**
   * 提取 schema 中 properties.code.enum 的错误码集合。
   *
   * @param schema 已解析的 schema 映射
   * @return 错误码集合
   */
  @SuppressWarnings("unchecked")
  private static Set<String> codeEnum(Map<String, Object> schema) {
    // 逐层定位 properties.code.enum 中的错误码列表
    Map<String, Object> properties = (Map<String, Object>) schema.get("properties");
    Map<String, Object> code = (Map<String, Object>) properties.get("code");
    List<String> enumValues = (List<String>) code.get("enum");
    return Set.copyOf(enumValues);
  }
}
