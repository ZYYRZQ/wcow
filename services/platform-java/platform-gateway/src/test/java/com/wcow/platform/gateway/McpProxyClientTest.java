package com.wcow.platform.gateway;

import com.sun.net.httpserver.HttpServer;
import com.wcow.platform.common.trace.TraceConstant;
import com.wcow.platform.common.trace.TraceContextDto;
import com.wcow.platform.gateway.config.UpstreamProperties;
import com.wcow.platform.gateway.proxy.McpProtocolConstant;
import com.wcow.platform.gateway.proxy.McpProxyClient;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.springframework.web.reactive.function.client.WebClient;

/**
 * {@link McpProxyClient} 的集成测试。
 *
 * <p>使用 JDK 内置 HttpServer 作为上游，验证转发请求携带追踪头与 MCP 协议头。
 */
class McpProxyClientTest {

  /**
   * 验证转发时上游收到当前 traceId 与 step+1，且其余 MCP 头保持透传。
   *
   * @throws Exception 启动或关闭上游服务失败
   */
  @Test
  void forwardPropagatesTraceHeaders() throws Exception {
    AtomicReference<String> traceIdHeader = new AtomicReference<>();
    AtomicReference<String> traceStepHeader = new AtomicReference<>();
    AtomicReference<String> protocolHeader = new AtomicReference<>();
    AtomicReference<String> acceptHeader = new AtomicReference<>();
    HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/mcp",
        exchange -> {
          traceIdHeader.set(exchange.getRequestHeaders().getFirst(TraceConstant.TRACE_ID_HEADER));
          traceStepHeader.set(
              exchange.getRequestHeaders().getFirst(TraceConstant.TRACE_STEP_HEADER));
          protocolHeader.set(exchange.getRequestHeaders().getFirst(McpProtocolConstant.HEADER));
          acceptHeader.set(exchange.getRequestHeaders().getFirst("Accept"));
          byte[] body =
              "{\"jsonrpc\":\"2.0\",\"id\":1,\"result\":{}}".getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().add("Content-Type", "application/json");
          exchange.sendResponseHeaders(200, body.length);
          try (OutputStream output = exchange.getResponseBody()) {
            output.write(body);
          }
        });
    server.start();
    try {
      String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/mcp";
      McpProxyClient client =
          new McpProxyClient(WebClient.builder(), new UpstreamProperties(Map.of("mcp-code", url)));
      client
          .forward(
              "mcp-code",
              "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}",
              null,
              null,
              McpProtocolConstant.VERSION,
              new TraceContextDto("t-java-11", 3L))
          .block();
    } finally {
      server.stop(0);
    }
    Assertions.assertEquals("t-java-11", traceIdHeader.get());
    Assertions.assertEquals("4", traceStepHeader.get());
    Assertions.assertEquals(McpProtocolConstant.VERSION, protocolHeader.get());
    Assertions.assertEquals("application/json, text/event-stream", acceptHeader.get());
  }
}
