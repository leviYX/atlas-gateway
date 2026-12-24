package dev.atlas.gateway.validation;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

class EventBatchValidatorTest {
    private static final String EVENT = """
            {"eventType":"map_click","eventTime":1,"eventId":"e","attributes":{"city":"杭州"}}
            """;
    private static final String BATCH = """
            {"events":[%s],"source":"vehicle","schemaVersion":1,"batchId":"b"}
            """;
    private final EventBatchValidator validator = new EventBatchValidator(2);

    private int validate(String json) throws IOException {
        // 模拟聚合后的分段请求体，验证成功和失败都不改变调用方的读指针和引用计数。
        byte[] data = ("!" + json).getBytes(StandardCharsets.UTF_8);
        int split = data.length / 2;
        ByteBuf body = Unpooled.compositeBuffer().addComponents(true,
                Unpooled.wrappedBuffer(data, 0, split),
                Unpooled.wrappedBuffer(data, split, data.length - split)).skipBytes(1);
        try {
            return validator.validate(body);
        } finally {
            assertEquals(1, body.readerIndex());
            assertEquals(1, body.refCnt());
            body.release();
        }
    }

    private void reject(String json) {
        try {
            validate(json);
            fail("Expected invalid batch: " + json);
        } catch (IOException | IllegalArgumentException expected) {
            // IngestHandler maps both malformed JSON and invalid batches to 400.
        }
    }

    @Test
    void validatesOnlyDirectFieldsAndCountsTheWholeBatch() throws IOException {
        String event = EVENT.replace("\"city\"", "\"extra\":[{\"eventTime\":0}],\"city\"");
        assertEquals(2, validate(BATCH.formatted(event + "," + EVENT)));
        reject(BATCH.formatted(EVENT + "," + event.replace("\"eventTime\":1", "\"ignored\":1")));
        reject(BATCH.formatted(EVENT.replace("{\"city\":\"杭州\"}", "null")));
        reject(BATCH.formatted(EVENT.replace("\"e\"", "\"   \"")));
    }

    @Test
    void keepsLastValueForDuplicateFieldsLikeReadTree() throws IOException {
        String event = EVENT.replace("\"eventTime\":1", "\"eventTime\":{},\"eventTime\":2");
        assertEquals(1, validate(BATCH.formatted(event).replace("\"events\":", "\"events\":[null],\"events\":")));
        reject(BATCH.formatted(EVENT.replace("\"eventTime\":1", "\"eventTime\":1,\"eventTime\":0")));
    }

    @Test
    void requiresPositiveLongAndIntegralSchemaVersion() throws IOException {
        assertEquals(1, validate(BATCH.formatted(EVENT.replace(":1,", ":" + Long.MAX_VALUE + ","))));
        for (String value : new String[]{"0", "-1", "1.0", "9223372036854775808", "\"1\""}) {
            reject(BATCH.formatted(EVENT.replace(":1,", ":" + value + ",")));
        }
        reject(BATCH.formatted(EVENT).replace("\"schemaVersion\":1", "\"schemaVersion\":1.0"));
    }

    @Test
    void checksTrailingTokensAndSkippedContent() {
        reject(BATCH.formatted(EVENT) + "{}");
        reject(BATCH.formatted(EVENT.replace("\"杭州\"", "[1,]")));
        reject(BATCH.formatted(EVENT.replace("\"杭州\"", "[".repeat(65) + "]".repeat(65))));
        reject(BATCH.formatted(EVENT).stripTrailing().substring(0, 30));
    }
}
