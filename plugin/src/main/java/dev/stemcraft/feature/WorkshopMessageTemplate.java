package dev.stemcraft.feature;

import java.util.Locale;
import java.util.Map;

/** Inserts workshop-feed values without treating them as MiniMessage markup. */
final class WorkshopMessageTemplate {
    private WorkshopMessageTemplate() {}

    static String render(String template, Map<String, String> values) {
        StringBuilder out = new StringBuilder(template.length());
        boolean inTag = false;
        char quote = 0;

        for (int i = 0; i < template.length();) {
            char c = template.charAt(i);
            if (c == '\\' && i + 1 < template.length()) {
                out.append(c).append(template.charAt(i + 1));
                i += 2;
                continue;
            }
            if (c == '{') {
                int end = template.indexOf('}', i + 1);
                if (end >= 0) {
                    String key = template.substring(i + 1, end).toLowerCase(Locale.ROOT);
                    if (values.containsKey(key)) {
                        String value = escapeText(values.get(key));
                        if (quote != 0) {
                            // Click targets, commands and other quoted tag arguments
                            // must keep their own delimiter escaped.
                            String delimiter = String.valueOf(quote);
                            value = value.replace(delimiter, "\\" + delimiter);
                        } else if (inTag && i > 0 && template.charAt(i - 1) == ':'
                                && end + 1 < template.length()
                                && (template.charAt(end + 1) == ':' || template.charAt(end + 1) == '>')) {
                            // The entire argument was unquoted. Quote it as a unit so
                            // a URL's colons or quotes cannot change the tag's syntax.
                            value = "'" + value.replace("'", "\\'") + "'";
                        } else if (inTag) {
                            // Don't substitute into tag names or fragmented,
                            // unquoted arguments. Quote the whole argument instead.
                            value = template.substring(i, end + 1);
                        }
                        out.append(value);
                        i = end + 1;
                        continue;
                    }
                }
            }
            if (inTag) {
                if (quote != 0) {
                    if (c == quote) quote = 0;
                } else if (c == '>') {
                    inTag = false;
                } else if (c == '\'' || c == '"') {
                    quote = c;
                }
            } else if (c == '<' && i + 1 < template.length() && !Character.isWhitespace(template.charAt(i + 1))) {
                inTag = true;
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    static String escapeText(String value) {
        return value == null ? "" : value.replace("\\", "\\\\").replace("<", "\\<");
    }
}
