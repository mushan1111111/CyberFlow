package com.cyberflow.admin.dashboard.mapper;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;
import java.util.Map;

@Mapper
public interface SiteOrderRankingMapper {
    String SITE_FILTERS = "<where>"
            + "<if test='f.ownerName != null'> AND FIND_IN_SET(s.admin_name, #{f.ownerName}) &gt; 0</if>"
            + "<if test='f.userGroup != null'> AND s.user_group = #{f.userGroup}</if>"
            + "<if test='f.domain != null'> AND s.site_domain LIKE CONCAT('%', #{f.domain}, '%')</if>"
            + "<if test='f.adminName != null'> AND (s.admin_name LIKE CONCAT('%', #{f.adminName}, '%') OR s.builder_username LIKE CONCAT('%', #{f.adminName}, '%'))</if>"
            + "<if test='f.themeName != null'> AND s.theme_name LIKE CONCAT('%', #{f.themeName}, '%')</if>"
            + "<if test='f.siteStartDate != null'> AND s.created_at &gt;= #{f.siteStartDate}</if>"
            + "<if test='f.siteEndDate != null'> AND s.created_at &lt; DATE_ADD(#{f.siteEndDate}, INTERVAL 1 DAY)</if>"
            + "</where>";

    String RANKING_CTE = "WITH scoped_sites AS (SELECT s.*, "
            + SiteIndexingHistoryMapper.NORMALIZED_SITE_DOMAIN + " AS normalized_domain FROM site_info s "
            + SITE_FILTERS + "), ranked_index AS (SELECT "
            + SiteIndexingHistoryMapper.NORMALIZED_HISTORY_DOMAIN + " AS normalized_domain, h.index_count, h.product_count, "
            + "ROW_NUMBER() OVER (PARTITION BY " + SiteIndexingHistoryMapper.NORMALIZED_HISTORY_DOMAIN
            + " ORDER BY h.recorded_at DESC, h.id DESC) AS rn FROM site_indexing_history h), "
            + "order_totals AS (SELECT " + OrderMapper.NORMALIZED_PRODUCT_HOST_SQL + " AS normalized_domain, user_group, "
            + "COUNT(*) AS total_orders, COALESCE(SUM(amount), 0) AS total_amount, "
            + "COUNT(DISTINCT " + OrderMapper.DEDUPLICATED_ORDER_KEY_SQL + ") AS deduplicated_orders, "
            + "COUNT(CASE WHEN pay_status_text = '已支付' THEN 1 END) AS successful_orders, "
            + "COALESCE(SUM(CASE WHEN pay_status_text = '已支付' THEN amount ELSE 0 END), 0) AS successful_amount, "
            + "GROUP_CONCAT(DISTINCT NULLIF(UPPER(TRIM(currency)), '') ORDER BY UPPER(TRIM(currency))) AS currencies "
            + "FROM orders <where>"
            + "<if test='f.ownerName != null'> AND FIND_IN_SET(admin_name, #{f.ownerName}) &gt; 0</if>"
            + "<if test='f.userGroup != null'> AND user_group = #{f.userGroup}</if>"
            + "<if test='f.startDate != null'> AND create_time &gt;= #{f.startDate}</if>"
            + "<if test='f.endDate != null'> AND create_time &lt; DATE_ADD(#{f.endDate}, INTERVAL 1 DAY)</if>"
            + "<if test='f.currency != null'> AND currency = #{f.currency}</if>"
            + "</where> GROUP BY " + OrderMapper.NORMALIZED_PRODUCT_HOST_SQL + ", user_group), "
            + "ranking AS (SELECT s.id, s.site_domain, s.admin_name, s.builder_username, s.user_group, s.created_at, s.theme_name, s.cat_names, s.product_category, "
            + "COALESCE(i.index_count, 0) AS index_count, COALESCE(i.product_count, 0) AS product_count, "
            + "COALESCE(o.total_orders, 0) AS total_orders, COALESCE(o.total_amount, 0) AS total_amount, "
            + "COALESCE(o.deduplicated_orders, 0) AS deduplicated_orders, "
            + "COALESCE(o.successful_orders, 0) AS successful_orders, COALESCE(o.successful_amount, 0) AS successful_amount, o.currencies "
            + "FROM scoped_sites s LEFT JOIN ranked_index i ON i.normalized_domain COLLATE utf8mb4_unicode_ci = "
            + "s.normalized_domain COLLATE utf8mb4_unicode_ci AND i.rn = 1 "
            + "LEFT JOIN order_totals o ON o.normalized_domain COLLATE utf8mb4_unicode_ci = s.normalized_domain COLLATE utf8mb4_unicode_ci "
            + "AND COALESCE(o.user_group, '') = COALESCE(s.user_group, '')) ";

    @Select({"<script>", "SELECT COUNT(*) FROM site_info s", SITE_FILTERS, "</script>"})
    long count(@Param("f") Map<String, Object> filters);

    // sortBy and sortOrder must come exclusively from the service's allowlist.
    @Select({"<script>", RANKING_CTE,
            "SELECT * FROM ranking ORDER BY ${sortBy} ${sortOrder}, site_domain ASC, id ASC LIMIT #{offset}, #{size}",
            "</script>"})
    List<Map<String, Object>> list(@Param("f") Map<String, Object> filters,
                                   @Param("sortBy") String sortBy, @Param("sortOrder") String sortOrder,
                                   @Param("offset") long offset, @Param("size") int size);

    /** Unpaginated ranking rows for Excel export. */
    @Select({"<script>", RANKING_CTE,
            "SELECT * FROM ranking ORDER BY ${sortBy} ${sortOrder}, site_domain ASC, id ASC",
            "</script>"})
    List<Map<String, Object>> listAll(@Param("f") Map<String, Object> filters,
                                      @Param("sortBy") String sortBy, @Param("sortOrder") String sortOrder);
}
