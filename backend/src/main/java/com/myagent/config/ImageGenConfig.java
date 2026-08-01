package com.myagent.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * AI 图片生成配置 — 对标 ChatGPT DALL·E / Gemini Imagen
 */
@Data
@Configuration
@ConfigurationProperties(prefix = "myagent.tool.image-gen")
public class ImageGenConfig {

    /** 提供商: openai | dashscope */
    private String provider = "openai";

    /** API Key */
    private String apiKey = "";

    /** API Base URL */
    private String baseUrl = "https://api.openai.com/v1/images/generations";

    /** 默认模型 */
    private String model = "dall-e-3";

    /** 默认图片尺寸 */
    private String defaultSize = "1024x1024";

    /** 默认图片质量 */
    private String defaultQuality = "standard";

    /** 生成图片数量 */
    private int n = 1;

    /** 请求超时(ms) */
    private int timeout = 60000;
}
