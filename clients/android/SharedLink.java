package com.xedstudio.mediadl;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class SharedLink {
    private static final Pattern LINK = Pattern.compile("https?://[^\\s<>\"]+", Pattern.CASE_INSENSITIVE);

    static String extract(CharSequence text) {
        Matcher match = LINK.matcher(text == null ? "" : text);
        return match.find() ? match.group().replaceFirst("[.,!?)\\]’”]+$", "") : "";
    }
}
