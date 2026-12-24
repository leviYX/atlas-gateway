package dev.atlas.gateway.validation;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufInputStream;

import java.io.IOException;
import java.io.InputStream;
import java.util.Set;

/** 只校验地图行为批次信封和事件公共字段，不保存事件或构建 JSON 对象树。 */
public final class EventBatchValidator {
    private static final Set<String> SOURCES = Set.of("vehicle", "app", "web");
    private static final Set<String> TYPES = Set.of("map_search", "map_click", "sug_impression", "sug_click");
    private static final JsonFactory FACTORY = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(64).build())
            .build();
    private final int maxEvents;

    public EventBatchValidator(int maxEvents) {
        this.maxEvents = maxEvents;
    }

    /** 整批通过后才返回事件数。duplicate 隔离读指针，底层 ByteBuf 仍由请求释放。 */
    public int validate(ByteBuf content) throws IOException {
        try (InputStream input = new ByteBufInputStream(content.duplicate(), false);
             JsonParser parser = FACTORY.createParser(input)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw new IllegalArgumentException("body must be a JSON object");
            }
            boolean batchId = false;
            boolean source = false;
            boolean version = false;
            int count = 0;
            // 和 readTree 一致，字段可以乱序，重复字段以最后一次出现的值为准。
            while (parser.nextToken() != JsonToken.END_OBJECT) {
                String field = parser.currentName();
                JsonToken value = parser.nextToken();
                switch (field) {
                    case "batchId" -> batchId = value == JsonToken.VALUE_STRING && !parser.getText().isBlank();
                    case "source" -> source = value == JsonToken.VALUE_STRING && SOURCES.contains(parser.getText());
                    case "schemaVersion" -> version = value == JsonToken.VALUE_NUMBER_INT
                            && parser.getNumberType() == JsonParser.NumberType.INT && parser.getIntValue() == 1;
                    case "events" -> {
                        if (value == JsonToken.START_ARRAY) {
                            count = readEvents(parser);
                            continue;
                        }
                        count = 0;
                    }
                }
                parser.skipChildren();
            }
            if (!batchId || !source || !version || count == 0 || parser.nextToken() != null) {
                throw new IllegalArgumentException("invalid event batch");
            }
            return count;
        }
    }

    private int readEvents(JsonParser parser) throws IOException {
        int count = 0;
        boolean valid = true;
        while (parser.nextToken() != JsonToken.END_ARRAY) {
            if (!valid || ++count > maxEvents || !parser.hasToken(JsonToken.START_OBJECT)) {
                valid = false;
                parser.skipChildren();
            } else {
                valid = readEvent(parser);
            }
        }
        return valid ? count : 0;
    }

    private static boolean readEvent(JsonParser parser) throws IOException {
        boolean id = false;
        boolean type = false;
        boolean time = false;
        boolean attributes = true;
        while (parser.nextToken() != JsonToken.END_OBJECT) {
            String field = parser.currentName();
            JsonToken value = parser.nextToken();
            switch (field) {
                case "eventId" -> id = value == JsonToken.VALUE_STRING && !parser.getText().isBlank();
                case "eventType" -> type = value == JsonToken.VALUE_STRING && TYPES.contains(parser.getText());
                case "eventTime" -> time = value == JsonToken.VALUE_NUMBER_INT
                        && parser.getNumberType() != JsonParser.NumberType.BIG_INTEGER && parser.getLongValue() > 0;
                case "attributes" -> attributes = value == JsonToken.START_OBJECT;
            }
            parser.skipChildren();
        }
        return id && type && time && attributes;
    }
}
