package com.waimai.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.waimai.entity.PlatformLog;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.Map;

public interface PlatformLogMapper extends BaseMapper<PlatformLog> {

    @Select("""
            SELECT
              COUNT(*) AS totalAll,
              COALESCE(SUM(CASE WHEN created_at >= #{todayStart} THEN 1 ELSE 0 END), 0) AS todayCount,
              COALESCE(SUM(CASE WHEN status_code >= 400 THEN 1 ELSE 0 END), 0) AS failCount,
              COALESCE(SUM(CASE WHEN actor_role = 'USER' THEN 1 ELSE 0 END), 0) AS userCount,
              COALESCE(SUM(CASE WHEN actor_role = 'MERCHANT' THEN 1 ELSE 0 END), 0) AS merchantCount,
              COALESCE(SUM(CASE WHEN actor_role = 'RIDER' THEN 1 ELSE 0 END), 0) AS riderCount,
              COALESCE(SUM(CASE WHEN actor_role = 'ADMIN' THEN 1 ELSE 0 END), 0) AS adminCount,
              COALESCE(SUM(CASE WHEN actor_role = 'GUEST' THEN 1 ELSE 0 END), 0) AS guestCount
            FROM platform_log
            """)
    Map<String, Object> selectOverviewStats(@Param("todayStart") LocalDateTime todayStart);
}
