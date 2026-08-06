package com.myagent.plugin.tool;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Map;

/**
 * 工具定义 — 预留扩展
 * 定义统一工具接口规范，后续可接入自定义工具、第三方API工具
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ToolDefinition {

    /** 工具唯一标识 */
    private String name;

    /** 工具描述 (给LLM理解用途) */
    private String description;

    /** 参数定义JSON Schema */
    private Map<String, Object> parametersSchema;

    /** 工具类别: api / function / mcp */
    @Builder.Default
    private String category = "function";

    /** 是否需要权限校验 */
    @Builder.Default
    private boolean requireAuth = false;

    /** 是否需要在执行前获得审批（由 myagent.tool-calling.approved-tools 放行） */
    @Builder.Default
    private boolean requiresApproval = false;

    /** 是否启用 */
    @Builder.Default
    private boolean enabled = true;

    /** 调用超时(ms) */
    @Builder.Default
    private long timeout = 30000;
}
