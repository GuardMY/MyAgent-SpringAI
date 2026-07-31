package com.myagent.core.intent;

/**
 * 意图类型枚举
 */
public enum IntentType {

    /** 闲聊问答 */
    CHAT("闲聊问答", false, false),

    /** 工具调用 */
    TOOL_CALL("工具调用", false, true),

    /** 任务规划 */
    TASK_PLAN("任务规划", true, false),

    /** 知识查询 */
    KNOWLEDGE_QUERY("知识查询", false, false),

    /** 文档检索 */
    RAG_SEARCH("文档检索", false, true);

    private final String displayName;
    private final boolean needPlan;
    private final boolean needTool;

    IntentType(String displayName, boolean needPlan, boolean needTool) {
        this.displayName = displayName;
        this.needPlan = needPlan;
        this.needTool = needTool;
    }

    public String getDisplayName() { return displayName; }
    public boolean isNeedPlan() { return needPlan; }
    public boolean isNeedTool() { return needTool; }
}
