package com.wcow.platform.architecture;

import com.wcow.platform.gateway.contract.ToolCatalogGen;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * 工具清单契约测试。
 *
 * <p>校验代码生成的 {@link ToolCatalogGen} 中的服务工具分组及 llm_chat 工具描述符 与 contracts/mcp/tools 下的契约文件保持一致。
 */
class ToolCatalogContractTest {

  /** 用于解析契约 JSON 文件的 JsonMapper。 */
  private final JsonMapper mapper = JsonMapper.builder().build();

  /**
   * 读取 contracts/mcp/tools 下所有工具契约，与生成类中的分组与描述符逐一比对。
   *
   * @throws Exception 读取或解析契约文件失败
   */
  @Test
  @SuppressWarnings("unchecked")
  void serviceToolsMatchContractGrouping() throws Exception {
    // 契约目录通过系统属性注入，默认回退到相对路径
    Path contractsDir = Path.of(System.getProperty("wcow.contracts.dir", "../../contracts"));
    Path toolsDir = contractsDir.resolve("mcp/tools");
    Map<String, List<String>> grouped = new TreeMap<>();
    Map<String, Map<String, Object>> descriptors = new LinkedHashMap<>();
    try (Stream<Path> files = Files.list(toolsDir)) {
      for (Path file : files.filter(path -> path.toString().endsWith(".json")).sorted().toList()) {
        Map<String, Object> tool = mapper.readValue(Files.readString(file), Map.class);
        String service = (String) tool.get("service");
        String name = (String) tool.get("name");
        // 按服务名归组工具名，并按工具名记录完整描述符
        grouped.computeIfAbsent(service, key -> new ArrayList<>()).add(name);
        descriptors.put(name, tool);
      }
    }
    // 每个服务下的工具名排序后再比较，忽略文件遍历顺序
    Map<String, List<String>> normalized = new TreeMap<>();
    grouped.forEach((service, names) -> normalized.put(service, names.stream().sorted().toList()));
    Assertions.assertEquals(normalized, new TreeMap<>(ToolCatalogGen.SERVICE_TOOLS));
    // 比对 llm_chat 工具描述符与生成类中内嵌的 JSON 完全一致
    Map<String, Object> llmChat = descriptors.get("llm_chat");
    Map<String, Object> descriptor =
        mapper.readValue(ToolCatalogGen.LLM_CHAT_DESCRIPTOR_JSON, Map.class);
    Assertions.assertEquals(llmChat, descriptor);
  }
}
