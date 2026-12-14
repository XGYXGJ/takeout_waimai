package com.waimai.controller;

import com.waimai.common.annotation.RequireRole;
import com.waimai.common.context.UserContext;
import com.waimai.common.result.R;
import com.waimai.service.AnnouncementService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class AnnouncementController {

    private final AnnouncementService announcementService;

    /* ---------- 管理端：公告 CRUD ---------- */

    @RequireRole("ADMIN")
    @GetMapping("/api/admin/announcements")
    public R<Map<String, Object>> adminList(@RequestParam(required = false) String keyword,
                                            @RequestParam(required = false) String targetRole,
                                            @RequestParam(required = false) Integer status,
                                            @RequestParam(required = false) String level,
                                            @RequestParam(defaultValue = "1") int page,
                                            @RequestParam(defaultValue = "15") int size) {
        return R.ok(announcementService.adminList(keyword, targetRole, status, level, page, size));
    }

    @RequireRole("ADMIN")
    @PostMapping("/api/admin/announcements")
    public R<Map<String, Object>> create(@RequestBody Map<String, Object> body) {
        return R.ok(announcementService.create(UserContext.userId(), body));
    }

    @RequireRole("ADMIN")
    @PutMapping("/api/admin/announcements/{id}")
    public R<Map<String, Object>> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        return R.ok(announcementService.update(id, body));
    }

    @RequireRole("ADMIN")
    @PutMapping("/api/admin/announcements/{id}/status")
    public R<Void> updateStatus(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        Integer status = body == null || body.get("status") == null ? 0 : Integer.valueOf(String.valueOf(body.get("status")));
        announcementService.updateStatus(id, status);
        return R.ok();
    }

    @RequireRole("ADMIN")
    @DeleteMapping("/api/admin/announcements/{id}")
    public R<Void> delete(@PathVariable Long id) {
        announcementService.delete(id);
        return R.ok();
    }

    /* ---------- 三端通用：公告箱与登录必读弹窗 ---------- */

    @GetMapping("/api/announcements")
    public R<Map<String, Object>> inbox() {
        return R.ok(announcementService.inbox(UserContext.userId()));
    }

    @GetMapping("/api/announcements/pending-popup")
    public R<List<Map<String, Object>>> pendingPopup() {
        return R.ok(announcementService.pendingPopup(UserContext.userId()));
    }

    @PostMapping("/api/announcements/{id}/ack")
    public R<Void> ack(@PathVariable Long id, @RequestBody(required = false) Map<String, Object> body) {
        boolean dismiss = body != null && Boolean.TRUE.equals(body.get("dismissPopup"));
        announcementService.ack(UserContext.userId(), id, dismiss);
        return R.ok();
    }

    @PostMapping("/api/announcements/read-all")
    public R<Void> readAll() {
        announcementService.readAll(UserContext.userId());
        return R.ok();
    }
}
