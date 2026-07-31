package com.myagent.core.memory;

import com.myagent.core.memory.impl.InstantMemory;
import com.myagent.core.memory.impl.LongTermMemory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 记忆定时维护任务
 * 自动清理过期瞬时记忆、归档低权重长期记忆、执行遗忘检查
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class MemoryMaintenanceScheduler {

    private final InstantMemory instantMemory;
    private final LongTermMemory longTermMemory;
    private final MemoryManager memoryManager;

    /**
     * 瞬时记忆清理 — 每5分钟执行一次
     * 清除30分钟无访问的会话瞬时记忆
     */
    @Scheduled(fixedRate = 300_000)
    public void cleanupInstantMemory() {
        log.debug("Running instant memory cleanup...");
        instantMemory.cleanup();
    }

    /**
     * 长期记忆归档 — 每天凌晨3点执行
     * 归档过期低权重记忆
     */
    @Scheduled(cron = "0 0 3 * * ?")
    public void archiveStaleMemories() {
        log.info("Running long-term memory archiving...");
        longTermMemory.archiveStaleMemories();
    }

    /**
     * 遗忘检查 — 每30分钟执行一次
     * 检查并移除低权重过期记忆
     */
    @Scheduled(fixedRate = 1_800_000)
    public void runForgetCheck() {
        log.debug("Running memory forget check...");
        // 对活跃会话执行遗忘检查
        // 注意: 生产环境应从Redis/DB获取活跃会话列表
        memoryManager.forgetCheck("default");
    }
}
