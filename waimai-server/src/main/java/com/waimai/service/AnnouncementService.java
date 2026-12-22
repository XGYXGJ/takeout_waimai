package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.common.exception.BizException;
import com.waimai.entity.AnnouncementRead;
import com.waimai.entity.PlatformAnnouncement;
import com.waimai.entity.User;
import com.waimai.mapper.AnnouncementReadMapper;
import com.waimai.mapper.PlatformAnnouncementMapper;
import com.waimai.mapper.UserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 平台公告系统：
 * <ul>
 *   <li>管理端：发布、编辑、置顶、上下架、删除公告，查看各条公告的已读与不再弹出人次；</li>
 *   <li>商家端 / 骑手端：登录时拉取未勾选「不再显示」的新公告强制弹窗（看完正文后才解锁「不再显示」）；</li>
 *   <li>用户端 / 商家端 / 骑手端：公告箱随时回看全部历史公告、标为已读。</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class AnnouncementService {

    private final PlatformAnnouncementMapper announcementMapper;
    private final AnnouncementReadMapper readMapper;
    private final UserMapper userMapper;
    private final OperationLogService operationLogService;

    private static final Set<String> VALID_LEVELS = Set.of("INFO", "IMPORTANT", "URGENT");

    /* ==================== 管理端 ==================== */

    public Map<String, Object> adminList(String keyword, String targetRole, Integer status, String level, int page, int size) {
        String kw = keyword == null ? "" : keyword.trim();
        QueryWrapper<PlatformAnnouncement> qw = new QueryWrapper<PlatformAnnouncement>()
                .eq(status != null, "status", status)
                .eq(level != null && !level.isBlank(), "level", level)
                .like(targetRole != null && !targetRole.isBlank() && !"ALL".equalsIgnoreCase(targetRole), "target_roles", targetRole)
                .and(!kw.isEmpty(), w -> w.like("title", kw).or().like("content", kw))
                .orderByDesc("pinned")
                .orderByDesc("published_at")
                .orderByDesc("id");
        List<PlatformAnnouncement> all = announcementMapper.selectList(qw);
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        int from = Math.min((safePage - 1) * safeSize, all.size());
        int to = Math.min(from + safeSize, all.size());
        List<PlatformAnnouncement> pageList = all.subList(from, to);

        Set<Long> ids = pageList.stream().map(PlatformAnnouncement::getId).collect(Collectors.toSet());
        Map<Long, long[]> stats = new HashMap<>(); // id -> [readCount, dismissCount]
        if (!ids.isEmpty()) {
            List<AnnouncementRead> reads = readMapper.selectList(new QueryWrapper<AnnouncementRead>()
                    .in("announcement_id", ids));
            for (AnnouncementRead r : reads) {
                long[] st = stats.computeIfAbsent(r.getAnnouncementId(), k -> new long[2]);
                st[0]++;
                if (r.getDismissPopup() != null && r.getDismissPopup() == 1) st[1]++;
            }
        }

        List<Map<String, Object>> records = new ArrayList<>(pageList.size());
        for (PlatformAnnouncement a : pageList) {
            long[] st = stats.getOrDefault(a.getId(), new long[]{0, 0});
            Map<String, Object> vo = toVo(a);
            vo.put("readCount", st[0]);
            vo.put("dismissCount", st[1]);
            records.add(vo);
        }
        return Map.of("total", all.size(), "records", records);
    }

    public Map<String, Object> create(Long adminUserId, Map<String, Object> body) {
        String title = str(body.get("title"));
        String content = str(body.get("content"));
        if (title.isBlank()) throw new BizException("请填写公告标题");
        if (content.isBlank()) throw new BizException("请填写公告正文");

        String targetRoles = normalizeTargetRoles(str(body.get("targetRoles")));
        String level = str(body.get("level")).toUpperCase();
        if (!VALID_LEVELS.contains(level)) level = "INFO";
        int pinned = boolInt(body.get("pinned"), 0);
        int status = body.get("status") == null ? 1 : (intVal(body.get("status"), 1) == 1 ? 1 : 0);

        User admin = adminUserId == null ? null : userMapper.selectById(adminUserId);
        PlatformAnnouncement a = new PlatformAnnouncement();
        a.setTitle(title);
        a.setContent(content);
        a.setTargetRoles(targetRoles);
        a.setLevel(level);
        a.setPinned(pinned);
        a.setStatus(status);
        a.setPublisherName(admin != null && admin.getNickname() != null ? admin.getNickname() : "平台运营");
        LocalDateTime now = LocalDateTime.now();
        a.setPublishedAt(now);
        a.setCreatedAt(now);
        a.setUpdatedAt(now);
        announcementMapper.insert(a);
        operationLogService.record("CREATE_ANNOUNCEMENT", "ANNOUNCEMENT", a.getId(), "发布公告：" + title);
        return toVo(a);
    }

    public Map<String, Object> update(Long id, Map<String, Object> body) {
        PlatformAnnouncement a = announcementMapper.selectById(id);
        if (a == null) throw new BizException("公告不存在");
        String title = str(body.get("title"));
        String content = str(body.get("content"));
        if (!title.isBlank()) a.setTitle(title);
        if (!content.isBlank()) a.setContent(content);
        if (body.containsKey("targetRoles")) a.setTargetRoles(normalizeTargetRoles(str(body.get("targetRoles"))));
        if (body.containsKey("level")) {
            String lv = str(body.get("level")).toUpperCase();
            if (VALID_LEVELS.contains(lv)) a.setLevel(lv);
        }
        if (body.containsKey("pinned")) a.setPinned(boolInt(body.get("pinned"), a.getPinned()));
        if (body.containsKey("status")) a.setStatus(intVal(body.get("status"), a.getStatus()) == 1 ? 1 : 0);
        a.setUpdatedAt(LocalDateTime.now());
        announcementMapper.updateById(a);
        operationLogService.record("UPDATE_ANNOUNCEMENT", "ANNOUNCEMENT", id, "编辑公告：" + a.getTitle());
        return toVo(a);
    }

    public void updateStatus(Long id, Integer status) {
        PlatformAnnouncement a = announcementMapper.selectById(id);
        if (a == null) throw new BizException("公告不存在");
        int next = (status != null && status == 1) ? 1 : 0;
        a.setStatus(next);
        if (next == 1) a.setPublishedAt(LocalDateTime.now());
        a.setUpdatedAt(LocalDateTime.now());
        announcementMapper.updateById(a);
        operationLogService.record("STATUS_ANNOUNCEMENT", "ANNOUNCEMENT", id, (next == 1 ? "发布公告：" : "下架公告：") + a.getTitle());
    }

    @Transactional
    public void delete(Long id) {
        PlatformAnnouncement a = announcementMapper.selectById(id);
        if (a == null) throw new BizException("公告不存在");
        readMapper.delete(new QueryWrapper<AnnouncementRead>().eq("announcement_id", id));
        announcementMapper.deleteById(id);
        operationLogService.record("DELETE_ANNOUNCEMENT", "ANNOUNCEMENT", id, "删除公告：" + a.getTitle());
    }

    /* ==================== 三端通用（用户 / 商家 / 骑手） ==================== */

    /** 公告箱：当前登录角色可见的全部已发布公告 + 未读计数 */
    public Map<String, Object> inbox(Long userId) {
        String role = roleOf(userId);
        List<PlatformAnnouncement> visible = visibleAnnouncements(role);
        Map<Long, AnnouncementRead> readMap = readMapOf(userId, visible);

        List<Map<String, Object>> records = new ArrayList<>(visible.size());
        int unreadCount = 0;
        for (PlatformAnnouncement a : visible) {
            AnnouncementRead r = readMap.get(a.getId());
            boolean isRead = r != null;
            if (!isRead) unreadCount++;
            Map<String, Object> vo = toVo(a);
            vo.put("isRead", isRead);
            vo.put("dismissPopup", r != null && r.getDismissPopup() != null && r.getDismissPopup() == 1);
            vo.put("readAt", r != null ? r.getReadAt() : null);
            records.add(vo);
        }
        return Map.of("records", records, "unreadCount", unreadCount);
    }

    /** 登录弹窗队列：返回尚未勾选「不再显示」的新公告（最多 5 条） */
    public List<Map<String, Object>> pendingPopup(Long userId) {
        String role = roleOf(userId);
        List<PlatformAnnouncement> visible = visibleAnnouncements(role);
        Map<Long, AnnouncementRead> readMap = readMapOf(userId, visible);
        List<Map<String, Object>> out = new ArrayList<>();
        for (PlatformAnnouncement a : visible) {
            AnnouncementRead r = readMap.get(a.getId());
            boolean dismissed = r != null && r.getDismissPopup() != null && r.getDismissPopup() == 1;
            if (!dismissed) {
                Map<String, Object> vo = toVo(a);
                vo.put("isRead", r != null);
                vo.put("dismissPopup", false);
                out.add(vo);
                if (out.size() >= 5) break;
            }
        }
        return out;
    }

    /** 标记已读，并可选永久不再弹出 */
    public void ack(Long userId, Long announcementId, boolean dismissPopup) {
        PlatformAnnouncement a = announcementMapper.selectById(announcementId);
        if (a == null || !Integer.valueOf(1).equals(a.getStatus())) {
            throw new BizException("公告不存在或已下架");
        }
        String role = roleOf(userId);
        if (!matchesRole(a.getTargetRoles(), role)) {
            throw new BizException("无权访问该公告");
        }
        AnnouncementRead exist = readMapper.selectOne(new QueryWrapper<AnnouncementRead>()
                .eq("announcement_id", announcementId).eq("user_id", userId));
        LocalDateTime now = LocalDateTime.now();
        if (exist == null) {
            AnnouncementRead r = new AnnouncementRead();
            r.setAnnouncementId(announcementId);
            r.setUserId(userId);
            r.setDismissPopup(dismissPopup ? 1 : 0);
            r.setReadAt(now);
            readMapper.insert(r);
        } else {
            if (dismissPopup) exist.setDismissPopup(1);
            exist.setReadAt(now);
            readMapper.updateById(exist);
        }
    }

    /** 公告箱一键全部标为已读（保留原 dismissPopup 状态） */
    public void readAll(Long userId) {
        String role = roleOf(userId);
        List<PlatformAnnouncement> visible = visibleAnnouncements(role);
        Map<Long, AnnouncementRead> readMap = readMapOf(userId, visible);
        LocalDateTime now = LocalDateTime.now();
        for (PlatformAnnouncement a : visible) {
            if (!readMap.containsKey(a.getId())) {
                AnnouncementRead r = new AnnouncementRead();
                r.setAnnouncementId(a.getId());
                r.setUserId(userId);
                r.setDismissPopup(0);
                r.setReadAt(now);
                readMapper.insert(r);
            }
        }
    }

    /* ==================== 内部辅助 ==================== */

    private String roleOf(Long userId) {
        User u = userId == null ? null : userMapper.selectById(userId);
        return u != null && u.getRole() != null ? u.getRole().toUpperCase() : "USER";
    }

    private List<PlatformAnnouncement> visibleAnnouncements(String role) {
        String safeRole = (role == null || role.isBlank()) ? "USER" : role.trim().toUpperCase();
        // 先在 SQL 层按角色条件过滤后再 LIMIT 50，避免其他角色公告占满前 50 条导致漏公告
        QueryWrapper<PlatformAnnouncement> qw = new QueryWrapper<PlatformAnnouncement>()
                .eq("status", 1)
                .and(w -> w.isNull("target_roles")
                        .or().eq("target_roles", "")
                        .or().like("target_roles", "ALL")
                        .or().like("target_roles", safeRole))
                .orderByDesc("pinned")
                .orderByDesc("published_at")
                .orderByDesc("id")
                .last("limit 50");
        List<PlatformAnnouncement> rows = announcementMapper.selectList(qw);
        return rows.stream().filter(a -> matchesRole(a.getTargetRoles(), safeRole)).toList();
    }

    private boolean matchesRole(String targetRoles, String userRole) {
        if (targetRoles == null || targetRoles.isBlank()) return true;
        for (String p : targetRoles.split(",")) {
            String t = p.trim().toUpperCase();
            if ("ALL".equals(t) || t.equals(userRole)) return true;
        }
        return false;
    }

    private Map<Long, AnnouncementRead> readMapOf(Long userId, List<PlatformAnnouncement> visible) {
        if (userId == null || visible.isEmpty()) return Collections.emptyMap();
        Set<Long> ids = visible.stream().map(PlatformAnnouncement::getId).collect(Collectors.toSet());
        return readMapper.selectList(new QueryWrapper<AnnouncementRead>()
                        .eq("user_id", userId)
                        .in("announcement_id", ids))
                .stream()
                .collect(Collectors.toMap(AnnouncementRead::getAnnouncementId, r -> r, (a, b) -> a));
    }

    private String normalizeTargetRoles(String raw) {
        if (raw == null || raw.isBlank()) return "ALL";
        List<String> valid = new ArrayList<>();
        for (String s : raw.split(",")) {
            String t = s.trim().toUpperCase();
            if ("ALL".equals(t)) return "ALL";
            if (Set.of("USER", "MERCHANT", "RIDER").contains(t) && !valid.contains(t)) {
                valid.add(t);
            }
        }
        return valid.isEmpty() ? "ALL" : String.join(",", valid);
    }

    private Map<String, Object> toVo(PlatformAnnouncement a) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", a.getId());
        m.put("title", a.getTitle());
        m.put("content", a.getContent());
        m.put("targetRoles", a.getTargetRoles());
        m.put("level", a.getLevel());
        m.put("pinned", a.getPinned());
        m.put("status", a.getStatus());
        m.put("publisherName", a.getPublisherName());
        m.put("publishedAt", a.getPublishedAt());
        m.put("createdAt", a.getCreatedAt());
        m.put("updatedAt", a.getUpdatedAt());
        return m;
    }

    private String str(Object o) {
        return o == null ? "" : String.valueOf(o).trim();
    }

    private int boolInt(Object o, int def) {
        if (o == null) return def;
        if (o instanceof Boolean b) return b ? 1 : 0;
        String s = String.valueOf(o).trim().toLowerCase();
        return ("true".equals(s) || "1".equals(s)) ? 1 : 0;
    }

    private int intVal(Object o, int def) {
        if (o == null) return def;
        try {
            return Integer.parseInt(String.valueOf(o).trim());
        } catch (Exception e) {
            return def;
        }
    }
}
