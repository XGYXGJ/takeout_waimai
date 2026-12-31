package com.waimai.common.util;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;

import java.io.Serializable;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 批量查询与集合分组通用工具，消除全后端几十处重复的 selectBatchIds + Collectors.toMap 样板代码与 N+1 查询。
 */
public final class BatchLoaders {

    private BatchLoaders() {}

    /** 按主键集合批量拉取并构造成 id -> Entity Map（自动判空、去重、单测 stub 兼容） */
    public static <T, ID extends Serializable> Map<ID, T> mapById(BaseMapper<T> mapper, Collection<ID> ids, Function<T, ID> idFn) {
        if (mapper == null || ids == null || ids.isEmpty()) return Collections.emptyMap();
        Set<ID> unique = ids.stream().filter(Objects::nonNull).collect(Collectors.toSet());
        if (unique.isEmpty()) return Collections.emptyMap();
        List<T> rows = mapper.selectBatchIds(unique);
        if (rows == null || rows.isEmpty()) return Collections.emptyMap();
        Map<ID, T> map = new HashMap<>(rows.size() * 2);
        for (T row : rows) {
            if (row != null) {
                ID id = idFn.apply(row);
                if (id != null) map.putIfAbsent(id, row);
            }
        }
        return map;
    }

    /** 将实体列表按外键分组为 Map<K, List<T>> */
    public static <T, K> Map<K, List<T>> groupBy(Collection<T> rows, Function<T, K> keyFn) {
        if (rows == null || rows.isEmpty()) return Collections.emptyMap();
        Map<K, List<T>> grouped = new HashMap<>();
        for (T row : rows) {
            if (row == null) continue;
            K k = keyFn.apply(row);
            if (k != null) {
                grouped.computeIfAbsent(k, ignored -> new ArrayList<>()).add(row);
            }
        }
        return grouped;
    }
}
