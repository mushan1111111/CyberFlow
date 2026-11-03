package com.cyberflow.admin.common;

import com.baomidou.mybatisplus.core.toolkit.PluginUtils;
import com.baomidou.mybatisplus.extension.plugins.handler.MultiDataPermissionHandler;
import com.baomidou.mybatisplus.extension.plugins.inner.DataPermissionInterceptor;
import net.sf.jsqlparser.expression.Expression;
import net.sf.jsqlparser.parser.CCJSqlParserUtil;
import net.sf.jsqlparser.schema.Table;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.executor.statement.StatementHandler;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;

import java.sql.Connection;
import java.util.List;
import java.util.Set;
import java.util.ArrayList;
import java.util.regex.Pattern;
import java.util.function.Supplier;
import java.util.stream.Collectors;

/** Reversible reporting exclusion, applied before aggregation, pagination and export. */
public class ExcludedGroupQueryInterceptor extends DataPermissionInterceptor {
    private static final Pattern JSON_TABLE = Pattern.compile("(?i)\\bJSON_TABLE\\s*\\(");
    private static final Set<String> GROUP_TABLES = Set.of("orders", "site_info", "retired_site_info", "special_channel_orders");
    private final Supplier<List<String>> groups;
    private final ThreadLocal<List<String>> queryGroups = new ThreadLocal<>();

    public ExcludedGroupQueryInterceptor(Supplier<List<String>> groups) {
        this.groups = groups;
        setDataPermissionHandler(new MultiDataPermissionHandler() {
            @Override
            public Expression getSqlSegment(Table table, Expression where, String statement) {
                if (!GROUP_TABLES.contains(table.getName().replace("`", "").toLowerCase(java.util.Locale.ROOT))) return null;
                String alias = table.getAlias() == null ? table.getFullyQualifiedName() : table.getAlias().getName();
                String values = queryGroups.get().stream().map(value -> "'" + value.replace("'", "''") + "'")
                        .collect(Collectors.joining(","));
                try {
                    return CCJSqlParserUtil.parseCondExpression("(" + alias + ".user_group IS NULL OR "
                            + alias + ".user_group NOT IN (" + values + "))");
                } catch (Exception e) { throw new IllegalStateException("无法应用组别排除规则", e); }
            }
        });
    }

    @Override
    public void beforeQuery(Executor executor, MappedStatement ms, Object parameter, RowBounds rowBounds,
                            ResultHandler resultHandler, BoundSql boundSql) {
        if (!ms.getId().startsWith("com.cyberflow.admin.dashboard.mapper.")) return;
        if (ms.getId().startsWith("com.cyberflow.admin.dashboard.mapper.SpecialChannelOrderMapper.")) return;
        List<String> excluded = groups.get();
        if (!excluded.isEmpty()) PluginUtils.mpBoundSql(boundSql).sql(filterSql(boundSql.getSql(), excluded));
    }

    public String filterSql(String sql, List<String> excluded) {
        if (excluded.isEmpty()) return sql;
        queryGroups.set(excluded);
        try {
            // JSQLParser does not understand MySQL's JSON_TABLE COLUMNS clause.
            // Treat each table function as an opaque FROM item; its arguments stay byte-for-byte intact.
            List<String> functions = new ArrayList<>();
            String protectedSql = sql;
            var match = JSON_TABLE.matcher(protectedSql);
            while (match.find()) {
                int start = match.start();
                int open = match.end() - 1;
                int end = functionEnd(protectedSql, open);
                String name = "__cf_json_table_" + functions.size();
                functions.add(protectedSql.substring(start, end));
                protectedSql = protectedSql.substring(0, start) + name + protectedSql.substring(end);
                match = JSON_TABLE.matcher(protectedSql);
            }
            String filtered = parserSingle(protectedSql, "excluded-groups");
            for (int i = 0; i < functions.size(); i++) filtered = filtered.replace("__cf_json_table_" + i, functions.get(i));
            return filtered;
        }
        finally { queryGroups.remove(); }
    }

    private static int functionEnd(String sql, int open) {
        int depth = 0;
        char quote = 0;
        for (int i = open; i < sql.length(); i++) {
            char c = sql.charAt(i);
            if (quote != 0) {
                if (c == '\\') i++;
                else if (c == quote) {
                    if (i + 1 < sql.length() && sql.charAt(i + 1) == quote) i++;
                    else quote = 0;
                }
            } else if (c == '\'' || c == '"' || c == '`') quote = c;
            else if (c == '(') depth++;
            else if (c == ')' && --depth == 0) return i + 1;
        }
        throw new IllegalArgumentException("JSON_TABLE 表达式不完整");
    }

    // Exclusion changes visibility and settlement only; it must never rewrite mutations.
    @Override
    public void beforePrepare(StatementHandler sh, Connection connection, Integer timeout) { }
}
