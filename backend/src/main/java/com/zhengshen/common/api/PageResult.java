package com.zhengshen.common.api;

import com.zhengshen.config.JacksonConfig;
import tools.jackson.databind.annotation.JsonSerialize;

import java.util.List;

public record PageResult<T>(
        List<T> records,
        @JsonSerialize(using = JacksonConfig.NumericLongSerializer.class)
        long total,
        int page,
        int size
) {
}
