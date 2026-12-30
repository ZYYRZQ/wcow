package com.wcow.platform.gateway.proxy;

/**
 * MCP 协议版本常量。
 *
 * <p>定义网关统一校验与透传的 MCP 协议版本及对应请求头名称。
 */
public final class McpProtocolConstant {

  /** 网关统一支持的 MCP 协议版本。 */
  public static final String VERSION = "2025-11-25";

  /** 客户端与网关传递 MCP 协议版本的请求头名称。 */
  public static final String HEADER = "MCP-Protocol-Version";

  /** 禁止实例化常量类。 */
  private McpProtocolConstant() {}
}
