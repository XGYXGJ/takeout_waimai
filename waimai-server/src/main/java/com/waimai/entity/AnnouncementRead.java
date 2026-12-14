package com.waimai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("announcement_read")
public class AnnouncementRead {
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private Long announcementId;

    private Long userId;

    /** 1=已看完并勾选不再弹出，0=仅普通已读 */
    private Integer dismissPopup;

    private LocalDateTime readAt;
}
