package com.myagent.plugin.tool.impl;

import com.myagent.plugin.tool.ToolDefinition;
import com.myagent.plugin.tool.ToolExecutor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/**
 * 安全数据库查询工具 — 对标 Dify SQL 节点 / 阿里百炼数据库查询 / 钉钉 AI 企业数据查询
 *
 * 安全措施（对标企业级实现）：
 * - 仅允许 SELECT 只读查询
 * - 禁止 DDL/DML/DCL 语句 (INSERT/UPDATE/DELETE/DROP/ALTER/TRUNCATE/GRANT/REVOKE)
 * - 结果行数限制 (防止全表扫描)
 * - 查询超时控制
 * - 多数据库支持 (通过 DataSource 自动适配)
 */
@Slf4j
@Component
public class SqlQueryTool implements ToolExecutor {

    private final DataSource dataSource;

    private static final String NAME = "sql_query";
    private static final int MAX_ROWS = 1000;
    private static final int QUERY_TIMEOUT_SECONDS = 30;

    /** 禁止的 SQL 关键词 */
    private static final Set<String> FORBIDDEN_KEYWORDS = Set.of(
            "INSERT", "UPDATE", "DELETE", "DROP", "ALTER", "TRUNCATE",
            "CREATE", "GRANT", "REVOKE", "REPLACE", "MERGE", "EXEC", "EXECUTE",
            "CALL", "LOAD", "IMPORT", "RENAME", "SET ", "LOCK", "UNLOCK",
            "BEGIN", "COMMIT", "ROLLBACK", "SAVEPOINT"
    );

    public SqlQueryTool(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public ToolResult execute(Map<String, Object> parameters) {
        long start = System.currentTimeMillis();
        String sql = (String) parameters.getOrDefault("sql", "");
        int limit = parameters.containsKey("limit")
                ? Math.min(((Number) parameters.get("limit")).intValue(), MAX_ROWS)
                : 100;

        if (sql == null || sql.isBlank()) {
            return ToolResult.fail("SQL 查询语句不能为空", System.currentTimeMillis() - start);
        }

        // 安全检查
        String validationError = validateSql(sql);
        if (validationError != null) {
            return ToolResult.fail(validationError, System.currentTimeMillis() - start);
        }

        // 自动添加 LIMIT (如果用户没加)
        String upperSql = sql.toUpperCase().trim();
        if (!upperSql.contains("LIMIT") && !upperSql.contains("TOP") && !upperSql.contains("ROWNUM")) {
            sql = sql.trim();
            if (sql.endsWith(";")) {
                sql = sql.substring(0, sql.length() - 1);
                sql += " LIMIT " + limit;
            } else {
                sql += " LIMIT " + limit;
            }
        }

        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement(sql)) {

            stmt.setQueryTimeout(QUERY_TIMEOUT_SECONDS);

            // 判断是查询还是更新 (双重安全检查)
            if (stmt.execute()) {
                try (ResultSet rs = stmt.getResultSet()) {
                    String result = formatResultSet(rs, sql, limit);
                    long duration = System.currentTimeMillis() - start;
                    log.info("SQL query completed: rows affected, duration={}ms", duration);
                    return ToolResult.ok(result, duration);
                }
            } else {
                return ToolResult.fail("未返回结果集（不是查询语句）",
                        System.currentTimeMillis() - start);
            }

        } catch (SQLException e) {
            log.error("SQL query failed: {}", sql, e);
            return ToolResult.fail("SQL 查询失败: " + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * SQL 安全检查 — 仅允许 SELECT 只读查询
     */
    private String validateSql(String sql) {
        String upper = sql.toUpperCase().trim();

        // 必须以 SELECT 开头 (去除注释和空格后)
        String stripped = upper
                .replaceAll("--[^\n]*", "")
                .replaceAll("/\\*.*?\\*/", "")
                .replaceAll("\\s+", " ")
                .trim();

        if (!stripped.startsWith("SELECT") && !stripped.startsWith("WITH")
                && !stripped.startsWith("SHOW") && !stripped.startsWith("DESCRIBE")
                && !stripped.startsWith("DESC ") && !stripped.startsWith("EXPLAIN")) {
            return "安全限制: 仅允许 SELECT / SHOW / DESCRIBE / EXPLAIN 查询语句";
        }

        // 检测禁止的关键词
        String[] words = stripped.split("\\s+");
        for (String word : words) {
            if (FORBIDDEN_KEYWORDS.contains(word)) {
                return "安全限制: 禁止使用 " + word + " 语句（只读查询模式）";
            }
        }

        // 也检查复合情况 (e.g. "INSERT INTO" 可能被空格分开)
        for (String forbidden : FORBIDDEN_KEYWORDS) {
            if (stripped.contains(forbidden + " ")) {
                return "安全限制: 检测到禁止的关键词 " + forbidden;
            }
        }

        return null;
    }

    /**
     * 格式化结果为 Markdown 表格 — 对标 Dify 的结果展示
     */
    private String formatResultSet(ResultSet rs, String sql, int limit) throws SQLException {
        ResultSetMetaData meta = rs.getMetaData();
        int columnCount = meta.getColumnCount();

        StringBuilder sb = new StringBuilder();
        sb.append("## SQL 查询结果\n\n");

        // 表头
        sb.append("| ");
        for (int i = 1; i <= columnCount; i++) {
            sb.append("**").append(meta.getColumnLabel(i)).append("** | ");
        }
        sb.append("\n|");
        for (int i = 1; i <= columnCount; i++) {
            sb.append("---|");
        }
        sb.append("\n");

        // 数据行
        int rowCount = 0;
        while (rs.next() && rowCount < limit) {
            sb.append("| ");
            for (int i = 1; i <= columnCount; i++) {
                String value = rs.getString(i);
                if (value == null) {
                    sb.append("NULL | ");
                } else {
                    // 截断过长字段
                    if (value.length() > 200) {
                        value = value.substring(0, 200) + "...";
                    }
                    // 转义管道符
                    value = value.replace("|", "\\|").replace("\n", " ");
                    sb.append(value).append(" | ");
                }
            }
            sb.append("\n");
            rowCount++;
        }

        sb.append("\n---\n");
        sb.append("查询语句: `").append(sql.length() > 200 ? sql.substring(0, 200) + "..." : sql).append("`\n");
        sb.append("返回行数: ").append(rowCount);

        if (rs.next()) {
            sb.append(" (已截断，最大返回 ").append(limit).append(" 行)");
        }
        sb.append("\n");

        return sb.toString();
    }

    @Override
    public ValidationResult validate(Map<String, Object> parameters) {
        String sql = (String) parameters.getOrDefault("sql", "");
        if (sql.isBlank()) {
            return ValidationResult.fail("参数 sql 不能为空");
        }
        // 长度限制
        if (sql.length() > 10000) {
            return ValidationResult.fail("SQL 语句过长 (最多10000字符)");
        }
        // 安全校验
        String err = validateSql(sql);
        if (err != null) {
            return ValidationResult.fail(err);
        }
        return ValidationResult.ok();
    }

    @Override
    public ToolDefinition getDefinition() {
        return ToolDefinition.builder()
                .name(NAME)
                .description("""
                        安全数据库查询工具：执行只读 SQL 查询并返回结果。
                        安全限制：
                        - 仅允许 SELECT / SHOW / DESCRIBE / EXPLAIN 查询
                        - 禁止任何写操作 (INSERT/UPDATE/DELETE/DROP等)
                        - 结果最多返回1000行
                        - 查询超时30秒

                        适用于：
                        - 查询业务数据并汇总分析
                        - 数据统计和报表生成
                        - 数据库表结构查询
                        - 根据数据回答用户问题""")
                .parametersSchema(Map.of(
                        "type", "object",
                        "properties", Map.of(
                                "sql", Map.of("type", "string", "description", "要执行的 SELECT 查询语句"),
                                "limit", Map.of("type", "integer", "description", "最大返回行数，默认100，最大1000")
                        ),
                        "required", List.of("sql")
                ))
                .category("function")
                .requireAuth(true)
                .enabled(false)
                .timeout(35000)
                .build();
    }

    @Override
    public String getName() {
        return NAME;
    }
}
