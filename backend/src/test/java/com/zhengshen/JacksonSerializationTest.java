package com.zhengshen;

import com.zhengshen.common.api.PageResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class JacksonSerializationTest {

    @Autowired
    private JsonMapper jsonMapper;

    record SampleDto(Long id, long primitiveId, LocalDateTime captureTime) {
    }

    @Test
    void serializesLongAsStringAndLocalDateTimeWithShanghaiOffset() {
        SampleDto dto = new SampleDto(
                1890123456789012345L,
                1890123456789012346L,
                LocalDateTime.of(2026, 12, 1, 14, 30, 45)
        );
        String json = jsonMapper.writeValueAsString(dto);
        JsonNode root = jsonMapper.readTree(json);

        assertThat(root.get("id").isString()).isTrue();
        assertThat(root.get("id").asString()).isEqualTo("1890123456789012345");
        assertThat(root.get("primitiveId").isString()).isTrue();
        assertThat(root.get("primitiveId").asString()).isEqualTo("1890123456789012346");
        assertThat(root.get("captureTime").asString()).isEqualTo("2026-12-01T14:30:45+08:00");
    }

    @Test
    void deserializesLocalDateTimeBothWithAndWithoutOffset() {
        String withOffset = "{\"id\":\"1001\",\"primitiveId\":\"1002\",\"captureTime\":\"2026-12-01T14:30:45+08:00\"}";
        String withUtc = "{\"id\":\"1001\",\"primitiveId\":\"1002\",\"captureTime\":\"2026-12-01T06:30:45Z\"}";
        String withoutOffset = "{\"id\":\"1001\",\"primitiveId\":\"1002\",\"captureTime\":\"2026-12-01T14:30:45\"}";

        LocalDateTime expected = LocalDateTime.of(2026, 12, 1, 14, 30, 45);
        assertThat(jsonMapper.readValue(withOffset, SampleDto.class).captureTime()).isEqualTo(expected);
        assertThat(jsonMapper.readValue(withUtc, SampleDto.class).captureTime()).isEqualTo(expected);
        assertThat(jsonMapper.readValue(withoutOffset, SampleDto.class).captureTime()).isEqualTo(expected);
    }

    @Test
    void pageResultSerializesCountAndPagingFieldsAsNumbers() {
        PageResult<String> pageResult = new PageResult<>(List.of("a", "b"), 42L, 1, 20);
        JsonNode root = jsonMapper.readTree(jsonMapper.writeValueAsString(pageResult));
        assertThat(root.get("total").isIntegralNumber()).isTrue();
        assertThat(root.get("total").asLong()).isEqualTo(42L);
        assertThat(root.get("page").isIntegralNumber()).isTrue();
        assertThat(root.get("size").isIntegralNumber()).isTrue();
    }
}
