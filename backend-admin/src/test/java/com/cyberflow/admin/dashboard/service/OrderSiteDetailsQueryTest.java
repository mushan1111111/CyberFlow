package com.cyberflow.admin.dashboard.service;

import com.cyberflow.admin.dashboard.mapper.OrderMapper;
import com.cyberflow.admin.dashboard.mapper.SiteIndexingHistoryMapper;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;

class OrderSiteDetailsQueryTest {
    @Test
    void indexingListAndExportIncludeCategoryDetailsAndFilterTheDisplayedField() {
        Configuration configuration = new Configuration();
        configuration.addMapper(SiteIndexingHistoryMapper.class);
        var parameters = Map.of("filters", Map.of("productCategory", "配饰"), "offset", 0, "size", 20);
        for (String method : new String[]{"listLatestSites", "streamLatestSites", "countLatestSites"}) {
            String sql = configuration.getMappedStatement(SiteIndexingHistoryMapper.class.getName() + "." + method)
                    .getBoundSql(parameters).getSql();
            assertTrue(sql.contains("JSON_UNQUOTE(s.cat_names) ELSE s.product_category END"));
            if (!method.startsWith("count")) assertTrue(sql.contains("s.cat_names, s.product_category"));
        }
    }

    @Test
    void orderListQueryIncludesRetiredSiteCategoryDetailsAndBuildType() {
        Configuration configuration = new Configuration();
        configuration.addMapper(OrderMapper.class);

        String sql = configuration.getMappedStatement(
                OrderMapper.class.getName() + ".listOrdersFiltered"
        ).getBoundSql(null).getSql();

        assertTrue(sql.contains("COALESCE(s.cat_names, r.cat_names) AS cat_names"));
        assertTrue(sql.contains("COALESCE(s.product_category, r.product_category, o.product_category) AS product_category"));
        assertTrue(sql.contains("COALESCE(s.site_tag, r.site_tag, o.site_tag)"));
        assertTrue(sql.contains("LEFT JOIN retired_site_info r"));
    }
}
