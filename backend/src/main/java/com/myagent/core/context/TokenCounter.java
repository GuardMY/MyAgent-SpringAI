package com.myagent.core.context;

import com.myagent.common.util.TokenUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Token计量器
 * 精准统计上下文的Token占用，适配不同LLM模型的Token换算规则
 */
@Slf4j
@Component
public class TokenCounter {

    /**
     * 统计文本Token数量
     */
    public int count(String text) {
        return TokenUtil.estimateTokens(text);
    }

    /**
     * 统计消息列表Token总量
     */
    public int countMessages(List<ContextManager.ContextMessage> messages) {
        if (messages == null || messages.isEmpty()) {
            return 0;
        }

        int total = 0;
        for (ContextManager.ContextMessage msg : messages) {
            // 每条消息有一定的格式开销 (~4 tokens)
            total += 4 + count(msg.getContent());
            if (msg.getRole() != null) {
                total += count(msg.getRole());
            }
        }
        return total;
    }

    /**
     * 统计多项内容Token汇总
     */
    public int countTotal(String... contents) {
        int total = 0;
        for (String content : contents) {
            if (content != null) {
                total += count(content);
            }
        }
        return total;
    }

    /**
     * 估算剩余可用Token
     */
    public int remaining(int maxTokens, int usedTokens, int bufferTokens) {
        return Math.max(0, maxTokens - usedTokens - bufferTokens);
    }
}
