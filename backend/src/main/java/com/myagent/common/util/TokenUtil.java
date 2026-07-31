package com.myagent.common.util;

import lombok.extern.slf4j.Slf4j;

import java.nio.charset.StandardCharsets;

/**
 * Token估算工具类
 * 使用启发式方法估算文本的Token数量
 * (生产环境建议使用Spring AI原生的Token计算器)
 */
@Slf4j
public class TokenUtil {

    /**
     * 粗略估算Token数量
     * 英文: ~4字符/token, 中文: ~1.5字符/token
     */
    public static int estimateTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }

        int chineseChars = 0;
        int otherChars = 0;

        for (char c : text.toCharArray()) {
            if (Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                    || Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                    || Character.UnicodeBlock.of(c) == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION) {
                chineseChars++;
            } else {
                otherChars++;
            }
        }

        // 英文约4字符=1 token, 中文约1.5字符=1 token
        return (int) Math.ceil(otherChars / 4.0 + chineseChars / 1.5);
    }

    /**
     * 计算字节数
     */
    public static int estimateBytes(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
