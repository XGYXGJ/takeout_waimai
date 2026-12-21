package com.waimai.service;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.waimai.ai.engine.LlmGateway;
import com.waimai.ai.engine.LlmModelRegistry;
import com.waimai.common.exception.BizException;
import com.waimai.dto.WebDTO;
import com.waimai.entity.AiModel;
import com.waimai.mapper.AiModelMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.*;

/**
 * AI 模型池管理：增删改查、启停、优先级排序、连通性测试。
 * 配置存于 ai_model 表，Java 原生 {@link LlmGateway} 按 priority 升序取用并在失败时逐级降级。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiModelService {

    private final AiModelMapper mapper;
    private final LlmModelRegistry modelRegistry;
    private final LlmGateway llmGateway;

    /** 全部模型（按优先级升序），API Key 脱敏 */
    public List<Map<String, Object>> list() {
        return mapper.selectList(new QueryWrapper<AiModel>().orderByAsc("priority", "id"))
                .stream().map(this::mask).toList();
    }

    public Long save(WebDTO.AiModelSaveReq req) {
        validate(req);
        AiModel m = new AiModel();
        m.setId(req.getId());
        m.setName(req.getName().trim());
        m.setProvider(req.getProvider().trim());
        m.setBaseUrl(blankToNull(req.getBaseUrl()));
        m.setApiKey(blankToNull(req.getApiKey()));
        m.setModelId(req.getModelId().trim());
        m.setEnabled(req.getEnabled() == null ? 1 : req.getEnabled());
        m.setTimeout(req.getTimeout() == null || req.getTimeout() <= 0 ? 30 : req.getTimeout());
        m.setRemark(blankToNull(req.getRemark()));

        if (req.getId() == null) {
            // 新增：默认排到末尾
            Integer p = req.getPriority();
            if (p == null) {
                Integer max = maxPriority();
                p = (max == null ? 100 : max + 10);
            }
            m.setPriority(p);
            mapper.insert(m);
        } else {
            AiModel exist = mapper.selectById(req.getId());
            if (exist == null) throw new BizException("模型不存在");
            // 前端编辑时若原样回传脱敏占位符 "******" 或留空，保留数据库中原有真实 API Key
            if (m.getApiKey() == null || "******".equals(m.getApiKey())) {
                m.setApiKey(exist.getApiKey());
            }
            m.setPriority(req.getPriority() == null ? exist.getPriority() : req.getPriority());
            mapper.updateById(m);
        }
        notifyReload();
        return m.getId();
    }

    public void remove(Long id) {
        if (mapper.selectById(id) == null) throw new BizException("模型不存在");
        mapper.deleteById(id);
        notifyReload();
    }

    /** 启用 / 禁用 */
    public void toggle(Long id, Integer enabled) {
        AiModel m = mapper.selectById(id);
        if (m == null) throw new BizException("模型不存在");
        m.setEnabled(enabled == null || enabled == 1 ? 1 : 0);
        mapper.updateById(m);
        notifyReload();
    }

    /**
     * 调整优先级：up 上移 / down 下移 / top 置顶。
     * 采用与相邻项交换 priority 的方式，避免全表重排。
     */
    public void move(Long id, String direction) {
        AiModel cur = mapper.selectById(id);
        if (cur == null) throw new BizException("模型不存在");

        if ("top".equalsIgnoreCase(direction)) {
            Integer min = minPriority();
            if (min != null && !min.equals(cur.getPriority())) {
                cur.setPriority(min - 10);
                mapper.updateById(cur);
                notifyReload();
            }
            return;
        }

        boolean up = "up".equalsIgnoreCase(direction);
        AiModel neighbour = up
                ? mapper.selectOne(new QueryWrapper<AiModel>()
                        .lt("priority", cur.getPriority()).orderByDesc("priority").last("limit 1"))
                : mapper.selectOne(new QueryWrapper<AiModel>()
                        .gt("priority", cur.getPriority()).orderByAsc("priority").last("limit 1"));
        if (neighbour == null) return; // 已在顶端或底端

        int cp = cur.getPriority();
        cur.setPriority(neighbour.getPriority());
        neighbour.setPriority(cp);
        mapper.updateById(cur);
        mapper.updateById(neighbour);
        notifyReload();
    }

    /**
     * 模型池运行状态：配置来源、当前生效模型、各模型最近一次调用结果与冷却剩余时间。
     * 管理端据此展示「现在实际在用哪个模型」。
     */
    public Map<String, Object> status() {
        return modelRegistry.status();
    }

    /** 配置变更后立即清除本地模型池缓存与失败冷却，让改动即时生效 */
    private void notifyReload() {
        modelRegistry.invalidate();
    }

    /** 连通性测试：使用表单配置实发一次测试请求（不落库） */
    public Map<String, Object> test(WebDTO.AiModelSaveReq req) {
        validate(req);
        AiModel target = new AiModel();
        target.setId(req.getId());
        target.setName(req.getName());
        target.setProvider(req.getProvider());
        target.setBaseUrl(req.getBaseUrl());
        target.setApiKey(resolveApiKey(req));
        target.setModelId(req.getModelId());
        target.setTimeout(req.getTimeout() == null ? 30 : req.getTimeout());
        return llmGateway.testModel(target);
    }

    /** 拉取该服务商当前可用的模型名列表（支持传 id 时从库中回查脱敏密钥） */
    public Map<String, Object> catalog(WebDTO.AiModelSaveReq req) {
        String provider = req == null ? "zen" : blankToNull(req.getProvider());
        String baseUrl = req == null ? null : blankToNull(req.getBaseUrl());
        String apiKey = req == null ? null : resolveApiKey(req);
        return llmGateway.fetchCatalog(provider, baseUrl, apiKey);
    }

    /** 按 id 取库中真实配置做连通性测试（列表页 apiKey 已脱敏，需从库里取） */
    public Map<String, Object> testById(Long id) {
        AiModel m = mapper.selectById(id);
        if (m == null) throw new BizException("模型不存在");
        WebDTO.AiModelSaveReq req = new WebDTO.AiModelSaveReq();
        req.setId(m.getId());
        req.setName(m.getName());
        req.setProvider(m.getProvider());
        req.setBaseUrl(m.getBaseUrl());
        req.setApiKey(m.getApiKey());
        req.setModelId(m.getModelId());
        req.setTimeout(m.getTimeout());
        return test(req);
    }

    private void validate(WebDTO.AiModelSaveReq req) {
        if (req == null) throw new BizException("参数为空");
        if (isBlank(req.getName())) throw new BizException("请填写模型名称");
        if (isBlank(req.getProvider())) throw new BizException("请选择服务商类型");
        if (isBlank(req.getModelId())) throw new BizException("请填写模型标识");
        String p = req.getProvider() == null ? "" : req.getProvider().trim();
        if (!Set.of("zen", "openai", "ollama").contains(p)) {
            throw new BizException("服务商类型仅支持 zen/openai/ollama");
        }
        if ("openai".equals(p) && isBlank(req.getBaseUrl())) {
            throw new BizException("OpenAI 兼容模型需填写 API 地址");
        }
        if ("ollama".equals(p) && isBlank(req.getBaseUrl())) {
            throw new BizException("Ollama 需填写服务地址");
        }
    }

    private Integer maxPriority() {
        AiModel m = mapper.selectOne(new QueryWrapper<AiModel>()
                .orderByDesc("priority").last("limit 1"));
        return m == null ? null : m.getPriority();
    }

    private Integer minPriority() {
        AiModel m = mapper.selectOne(new QueryWrapper<AiModel>()
                .orderByAsc("priority").last("limit 1"));
        return m == null ? null : m.getPriority();
    }

    private Map<String, Object> mask(AiModel m) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("id", m.getId());
        r.put("name", m.getName());
        r.put("provider", m.getProvider());
        r.put("baseUrl", m.getBaseUrl());
        r.put("apiKey", m.getApiKey() == null || m.getApiKey().isEmpty() ? "" : "******");
        r.put("hasKey", m.getApiKey() != null && !m.getApiKey().isEmpty());
        r.put("modelId", m.getModelId());
        r.put("enabled", m.getEnabled());
        r.put("priority", m.getPriority());
        r.put("timeout", m.getTimeout());
        r.put("remark", m.getRemark());
        return r;
    }

    /**
     * 测试/拉取模型目录时用的密钥：表单留空或回传脱敏占位符 "******" 表示「沿用已保存的密钥」。
     * 列表接口返回的 apiKey 是脱敏值，管理端编辑弹窗里也拿不到明文，
     * 若直接透传空值或 "******"，编辑一个配好 Key 的模型点「测试连接/拉取目录」必然鉴权失败。
     */
    private String resolveApiKey(WebDTO.AiModelSaveReq req) {
        if (req == null) return null;
        String raw = req.getApiKey();
        if (!isBlank(raw) && !"******".equals(raw.trim())) {
            return raw.trim();
        }
        if (req.getId() == null) return null;
        AiModel exist = mapper.selectById(req.getId());
        return exist == null ? null : exist.getApiKey();
    }

    private String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }

    private boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
