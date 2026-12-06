package com.fortis.usage;

import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;

/** Never allow Jackson to truncate fractional activity into a false measured zero. */
public final class UsageSecondsDeserializer extends ValueDeserializer<Integer> {
    @Override
    public Integer deserialize(JsonParser parser,DeserializationContext context) {
        if(!parser.hasToken(JsonToken.VALUE_NUMBER_INT))
            return context.reportInputMismatch(Integer.class,"observedSeconds must be a JSON integer.");
        return parser.getIntValue();
    }
}
