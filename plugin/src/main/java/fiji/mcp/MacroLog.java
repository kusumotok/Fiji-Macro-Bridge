package fiji.mcp;

import ij.IJ;
import org.json.JSONArray;
import org.json.JSONObject;

/** A bounded, replayable tail of Fiji's shared Log. Never consume another caller's cursor. */
final class MacroLog {
    private static final int MAX_LINES = 50;
    private static final int MAX_CHARS = 8192;
    private final String before;
    private final int initialLines;

    MacroLog() { this(read()); }

    // String constructor and snapshot overload allow deterministic log-tail
    // tests without a live ImageJ Log window.
    MacroLog(String before) {
        this.before = before;
        this.initialLines = count(before);
    }

    private static String read() {
        String text = IJ.getLog();
        return text == null ? "" : text;
    }

    private static int count(String text) {
        int n = text.isEmpty() || text.endsWith("\n") ? 0 : 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') n++;
        }
        return n;
    }

    JSONObject snapshot(JSONObject response) {
        return snapshot(response, read());
    }

    JSONObject snapshot(JSONObject response, String text) {
        int total = count(text);
        int added = Math.max(0, total - initialLines);
        // print("\\Clear") may refill the log beyond its old length before we poll.
        if (!text.startsWith(before)) {
            int common = 0;
            for (int i = 0; i < Math.min(text.length(), before.length()) && text.charAt(i) == before.charAt(i); i++) {
                if (text.charAt(i) == '\n') common++;
            }
            added = Math.max(0, total - common);
            response.put("log_reset", true);
        }
        response.put("log_total_lines", total).put("log_lines_added", added);
        if (added == 0) return response;

        // Walk backwards so a large log does not allocate a String per line.
        int end = text.endsWith("\n") ? text.length() - 1 : text.length();
        int start = end;
        int cursor = end;
        int retained = 0;
        while (retained < Math.min(added, MAX_LINES)) {
            int next = text.lastIndexOf('\n', cursor - 1) + 1;
            if (end - next > MAX_CHARS) {
                if (retained == 0) {
                    start = end - MAX_CHARS;
                    if (Character.isLowSurrogate(text.charAt(start))) start++;
                    retained = 1;
                    response.put("log_truncated", true);
                }
                break;
            }
            start = next;
            retained++;
            if (start == 0) break;
            // Keep the actual first retained character separate from the
            // separator used to search for an earlier line. In particular,
            // start==1 can follow an empty first line at index zero.
            cursor = start - 1;
        }
        response.put("log", new JSONArray(text.substring(start, end).split("\n", -1)));
        if (added > retained) response.put("log_omitted", added - retained);
        return response;
    }

    static JSONObject since(JSONObject result, int from) {
        if (from == 0 || !result.has("log") || result.optBoolean("log_reset")) return result;
        int total = result.getInt("log_total_lines");
        if (from > total) return result; // log cleared
        JSONObject copy = new JSONObject(result, JSONObject.getNames(result));
        JSONArray lines = result.getJSONArray("log");
        int wanted = Math.min(total - from, result.getInt("log_lines_added"));
        copy.remove("log");
        copy.remove("log_omitted");
        if (wanted == 0) {
            copy.remove("log_truncated");
        } else {
            JSONArray tail = new JSONArray();
            for (int i = Math.max(0, lines.length() - wanted); i < lines.length(); i++) {
                tail.put(lines.get(i));
            }
            copy.put("log", tail);
            if (wanted > lines.length()) copy.put("log_omitted", wanted - lines.length());
        }
        return copy;
    }
}
