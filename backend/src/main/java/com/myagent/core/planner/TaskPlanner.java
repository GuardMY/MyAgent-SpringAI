package com.myagent.core.planner;

import com.myagent.core.intent.IntentResult;

/**
 * 任务规划顶层接口
 * 支持扩展 ReAct规划、AutoGPT自主规划、多智能体协同规划等
 */
public interface TaskPlanner {

    /**
     * 解析任务复杂度
     * @param userInput 用户输入
     * @param intentResult 意图识别结果
     * @return complexity: simple / medium / complex
     */
    String assessComplexity(String userInput, IntentResult intentResult);

    /**
     * 创建任务执行计划
     * @param userInput 用户输入
     * @param context 上下文
     * @param intentResult 意图识别结果
     * @return 任务计划
     */
    TaskPlan createPlan(String userInput, String context, IntentResult intentResult);

    /**
     * 执行单个子任务
     * @param subTask 子任务
     * @param context 上下文
     * @return 执行后的子任务 (含结果)
     */
    SubTask executeStep(SubTask subTask, String context);

    /**
     * 汇总所有子任务结果
     * @param plan 任务计划
     * @return 汇总后的文本
     */
    String aggregate(TaskPlan plan);

    /**
     * 获取规划器名称
     */
    String getName();
}
