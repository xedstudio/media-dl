package com.xedstudio.mediadl;

/** Which older history entry a new attempt replaces. Kept free of Android classes so it is testable. */
final class HistoryRules {
    private HistoryRules() {}

    /** A finished attempt replaces earlier ones for the same link and format, but a failure never hides a saved file. */
    static boolean replaces(String url, String mode, boolean failed, String oldUrl, String oldMode, boolean oldFailed) {
        return !url.isEmpty() && url.equals(oldUrl) && mode.equals(oldMode) && (!failed || oldFailed);
    }
}
