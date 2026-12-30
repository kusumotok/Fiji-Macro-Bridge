package fiji.mcp;

import ij.measure.ResultsTable;
import ij.plugin.filter.Analyzer;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Arrays;

/** Headless tests: compile with ResultsPage, MacroLog, IJ1 and org.json. */
public final class DataEdges {
    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static JSONObject page(int offset, int limit) throws Exception {
        return ResultsPage.read(new JSONObject().put("offset", offset).put("limit", limit));
    }

    private static ResultsTable table() {
        ResultsTable rt = new ResultsTable();
        Analyzer.setResultsTable(rt);
        return rt;
    }

    private static void checkTable() throws Exception {
        ResultsTable rt = table();
        for (int i = 0; i < 3; i++) {
            rt.incrementCounter();
            rt.addValue("Label", i + 10);
        }
        rt.setValue("Label", 1, "text");
        rt.setValue("Label", 2, Double.NaN);
        check(page(0, 1).getJSONArray("columns").toString().equals("[\"Label\"]"), "measurement Label heading");
        check(page(0, 1).getJSONArray("rows").toString().equals("[[10]]"), "numeric Label");
        check(page(1, 2).getJSONArray("rows").toString().equals("[[\"text\"],[null]]"), "mixed Label");

        for (String heading : Arrays.asList("Label", "Specimen")) {
            rt = table();
            for (int i = 0; i < 3; i++) {
                rt.incrementCounter();
                if (i == 0) rt.addLabel(heading, "r0");
                if (i == 2) rt.addLabel(null, "");
                rt.addValue("Label", 10 + i);
                rt.addValue("Specimen", 20 + i);
                rt.addValue("Duplicate", 30 + i);
                rt.addValue("Other", 40 + i);
            }
            rt.setValue("Label", 1, "value");
            rt.setValue("Label", 2, Double.NaN);
            rt.setHeading(rt.getColumnIndex("Other"), "Duplicate");
            JSONObject first = page(0, 2), second = page(2, 1);
            String expected = new JSONArray(Arrays.asList(heading,"Label","Specimen","Duplicate","Duplicate")).toString();
            check(first.getJSONArray("columns").toString().equals(expected), first.toString());
            check(second.getJSONArray("columns").toString().equals(expected), second.toString());
            check(first.getJSONArray("rows").toString().equals("[[\"r0\",10,20,30,40],[null,\"value\",21,31,41]]"), first.toString());
            check(first.getInt("next_offset")==2, first.toString());
            check(second.getJSONArray("rows").toString().equals("[[null,null,22,32,42]]"), second.toString());
            check(!second.has("next_offset"), second.toString());
        }
        rt = table();
        rt.setHeading(0, "Label");
        JSONObject empty = page(0, 2);
        check(empty.getJSONArray("columns").toString().equals("[\"Label\"]") && empty.getJSONArray("rows").isEmpty(), empty.toString());

        // Existing row-label storage with no actual label values is still a
        // distinct column from a measurement using the same name.
        rt = table();
        rt.incrementCounter(); rt.addLabel("Label", null); rt.addValue("Label", 7);
        JSONObject unlabeled = page(0, 2);
        check(unlabeled.getJSONArray("columns").toString().equals("[\"Label\",\"Label\"]")
                && unlabeled.getJSONArray("rows").toString().equals("[[null,7]]"), unlabeled.toString());
        System.out.println("PASS ResultsPage mixed/duplicate/custom/empty/fully-unlabeled/cross-page columns");
    }

    private static JSONObject snapshot(String before, String after, String expected, int added) {
        JSONObject r = new MacroLog(before).snapshot(new JSONObject(), after);
        check(r.getInt("log_lines_added") == added, r.toString());
        check(r.getJSONArray("log").toString().equals(expected), r.toString());
        return r;
    }

    private static void checkLog() {
        snapshot("\n", "\nhello\n", "[\"hello\"]", 1);
        snapshot("", "\nhello\n", "[\"\",\"hello\"]", 2);
        snapshot("\n", "\n\n", "[\"\"]", 1);
        snapshot("one\n", "one\ntwo\n\n", "[\"two\",\"\"]", 2);
        snapshot("one\n", "one\ntwo", "[\"two\"]", 1);
        JSONObject reset = snapshot("one\ntwo\n", "one\nnew\n", "[\"new\"]", 1);
        check(reset.getBoolean("log_reset"), reset.toString());
        JSONObject r = snapshot("one\n", "one\ntwo\nthree\n", "[\"two\",\"three\"]", 2);
        check(MacroLog.since(r, 2).getJSONArray("log").toString().equals("[\"three\"]"), r.toString());
        StringBuilder lines = new StringBuilder();
        for (int i=0; i<51; i++) lines.append(i).append('\n');
        JSONObject bounded = new MacroLog("").snapshot(new JSONObject(), lines.toString());
        check(bounded.getJSONArray("log").length()==50 && bounded.getInt("log_omitted")==1
                && bounded.getJSONArray("log").getString(0).equals("1"), bounded.toString());
        StringBuilder longLine = new StringBuilder();
        for (int i=0;i<8193;i++) longLine.append('x');
        JSONObject truncated = new MacroLog("").snapshot(new JSONObject(), longLine.append('\n').toString());
        check(truncated.getBoolean("log_truncated") && truncated.getJSONArray("log").getString(0).length()==8192,
                "long log not bounded");
        System.out.println("PASS MacroLog initial empty lines, trailing empty line, reset, since and bounded tails");
    }

    public static void main(String[] args) throws Exception {
        checkTable();
        checkLog();
    }
}
