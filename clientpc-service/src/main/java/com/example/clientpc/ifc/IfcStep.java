package com.example.clientpc.ifc;

import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * IFC STEP (ISO 10303-21) 基础文本格式工具。
 */
final class IfcStep {

    private IfcStep() {
    }

    static String num(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("IFC 数值不能为 NaN 或无穷大");
        }
        double normalized = Math.abs(value) < 1e-9 ? 0.0 : value;
        String text = String.format(Locale.ROOT, "%.6f", normalized);
        text = text.replaceAll("0+$", "");
        if (text.endsWith(".")) {
            return text;
        }
        return text.contains(".") ? text : text + ".";
    }

    static String numberList(double... values) {
        StringBuilder builder = new StringBuilder("(");
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            builder.append(num(values[i]));
        }
        return builder.append(')').toString();
    }

    static String refList(Collection<String> refs) {
        return "(" + String.join(",", refs) + ")";
    }

    static String text(String value) {
        if (value == null) {
            return "$";
        }

        StringBuilder builder = new StringBuilder(value.length() + 2);
        builder.append('\'');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '\'') {
                builder.append("''");
            } else if (c == '\\') {
                builder.append("\\\\");
            } else if (c >= 32 && c <= 126) {
                builder.append(c);
            } else {
                builder.append("\\X2\\")
                        .append(String.format(Locale.ROOT, "%04X", (int) c))
                        .append("\\X0\\");
            }
        }
        return builder.append('\'').toString();
    }

    static String optionalText(String value) {
        return value == null || value.isBlank() ? "$" : text(value);
    }

    static String ids(List<String> ids) {
        if (ids == null || ids.isEmpty()) {
            return "()";
        }
        return "(" + String.join(",", ids) + ")";
    }
}
