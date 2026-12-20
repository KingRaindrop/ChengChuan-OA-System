package com.group.oa;

import com.fasterxml.jackson.databind.JsonNode;

public final class Inputs {
    private Inputs() {}
    public static String text(JsonNode body, String name, int maxLength) {
        var field = body.path(name);
        if (!field.isTextual()) throw new ApiError(400, "INVALID_INPUT");
        var value = field.textValue().strip();
        if (value.isBlank() || value.length() > maxLength || value.indexOf(0) >= 0)
            throw new ApiError(400, "INVALID_INPUT");
        return value;
    }
    public static int number(JsonNode body, String name, int min, int max) {
        var field = body.path(name);
        if (!field.isIntegralNumber() || !field.canConvertToInt() || field.intValue() < min || field.intValue() > max)
            throw new ApiError(400, "INVALID_INPUT");
        return field.intValue();
    }
}
