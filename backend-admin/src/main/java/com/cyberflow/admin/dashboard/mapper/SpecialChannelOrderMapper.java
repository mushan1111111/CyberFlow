package com.cyberflow.admin.dashboard.mapper;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Delete;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface SpecialChannelOrderMapper {
    @Select("SELECT COUNT(*) FROM special_channel_orders")
    long countAll();

    @Delete("DELETE FROM special_channel_orders")
    int deleteAll();

    record ImportedOrder(String orderKey, String adminName, String userGroup,
                         LocalDateTime submittedAt) {}

    @Select("SELECT COUNT(*) FROM special_channel_orders WHERE import_token = #{token}")
    int countImported(@Param("token") String token);

    @Select({"<script>", "SELECT COUNT(*) FROM special_channel_orders WHERE import_token = #{token} AND user_group IN",
            "<foreach collection='groups' item='g' open='(' separator=',' close=')'>#{g}</foreach>", "</script>"})
    int countExcluded(@Param("token") String token, @Param("groups") List<String> groups);

    @Select({"<script>", "SELECT COUNT(*) FROM special_channel_orders s WHERE s.import_token=#{token}",
            "<if test='groups != null and !groups.isEmpty()'> AND s.user_group NOT IN",
            "<foreach collection='groups' item='g' open='(' separator=',' close=')'>#{g}</foreach></if>",
            "AND EXISTS (SELECT 1 FROM orders o WHERE o.platform_order_num COLLATE utf8mb4_bin=s.order_key COLLATE utf8mb4_bin",
            "AND o.user_group COLLATE utf8mb4_unicode_ci=s.user_group COLLATE utf8mb4_unicode_ci)", "</script>"})
    int countAlreadySynced(@Param("token") String token, @Param("groups") List<String> groups);

    // The unique key also prevents two concurrent uploads from counting an order twice.
    @Insert({"<script>",
            "INSERT INTO special_channel_orders (order_key, admin_name, user_group, submitted_at, import_token) VALUES",
            "<foreach collection='orders' item='o' separator=','>",
            "(#{o.orderKey}, #{o.adminName}, #{o.userGroup}, #{o.submittedAt}, #{token})",
            "</foreach>",
            "ON DUPLICATE KEY UPDATE order_key = special_channel_orders.order_key",
            "</script>"})
    int insertOrders(@Param("orders") List<ImportedOrder> orders, @Param("token") String token);
}
