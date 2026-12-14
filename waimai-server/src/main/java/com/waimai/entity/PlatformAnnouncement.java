package com.waimai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("platform_announcement")
public class PlatformAnnouncement {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private String title;

    private String content;

    /** 目标受众：ALL / USER / MERCHANT / RIDER 或逗号组合如 MERCHANT,RIDER */
    private String targetRoles;

    /** 公告级别：INFO / IMPORTANT / URGENT */
    private String level;

    /** 是否置顶：1=置顶 / 0=普通 */
    private Integer pinned;

    /** 状态：1=已发布 / 0=已下架 */
    private Integer status;

    private String publisherName;

    private LocalDateTime publishedAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
