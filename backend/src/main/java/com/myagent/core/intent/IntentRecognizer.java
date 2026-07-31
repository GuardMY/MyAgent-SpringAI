package com.myagent.core.intent;

/**
 * 意图识别顶层接口
 * 支持扩展ML模型识别、向量相似度匹配等多种识别方式
 */
public interface IntentRecognizer {

    /**
     * 识别用户输入意图
     * @param userInput 用户输入文本
     * @param context 上下文 (可选，用于辅助判断)
     * @return 意图识别结果
     */
    IntentResult recognize(String userInput, String context);

    /**
     * 获取识别器名称
     */
    String getName();

    /**
     * 获取识别器优先级 (越高越先执行)
     */
    int getPriority();
}
