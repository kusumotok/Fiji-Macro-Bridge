package fiji.mcp;

import ij.measure.ResultsTable;
import org.json.JSONArray;
import org.json.JSONObject;
import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Hashtable;
import java.util.List;

/** The shared table is a live view; pages do not retain a Fiji snapshot. */
final class ResultsPage {
    static final int DEFAULT_LIMIT = 100;
    static final int MAX_LIMIT = 10000;

    static int integer(JSONObject obj, String key, int fallback, int min, int max) {
        if (!obj.has(key)) return fallback;
        Object raw = obj.get(key);
        if (!(raw instanceof Number)) throw new IllegalArgumentException(key + " must be an integer");
        double n = ((Number)raw).doubleValue();
        if (!Double.isFinite(n) || n != Math.rint(n) || n < min || n > max)
            throw new IllegalArgumentException(key + " must be an integer between " + min + " and " + max);
        return (int)n;
    }

    static JSONObject read(JSONObject args) throws Exception {
        int offset = integer(args, "offset", 0, 0, Integer.MAX_VALUE);
        int limit = integer(args, "limit", DEFAULT_LIMIT, 1, MAX_LIMIT);
        ResultsTable rt = ResultsTable.getResultsTable();
        JSONArray columns = new JSONArray(), rows = new JSONArray();
        int total = rt == null ? 0 : rt.size();
        JSONObject result = new JSONObject().put("columns", columns).put("rows", rows)
                .put("total", total).put("offset", offset);
        if (rt == null) return result;
        synchronized (rt) {
            total = rt.size();
            result.put("total", total);
            List<Integer> indices = new ArrayList<Integer>();
            // getHeadings() prepends the real row-label heading when rowLabels
            // exists. It may have the same name as a measurement column.
            // Measurement columns are identified by their real numeric index,
            // not by heading lookup, which always chooses the first duplicate.
            if (field(rt, "rowLabels") != null) {
                String labelHeading = rt.getHeadings()[0];
                columns.put(labelHeading == null ? "Label" : labelHeading);
                indices.add(-1);
            }
            for (int col = 0; col <= rt.getLastColumn(); col++) {
                if (!rt.columnExists(col)) continue;
                String heading = rt.getColumnHeading(col);
                columns.put(heading == null ? "C" + (col + 1) : heading);
                indices.add(col);
            }
            if (total == 0 || offset >= total) return result;
            Hashtable<?, ?> strings = strings(rt);
            int end = (int)Math.min((long)total, (long)offset + limit);
            for (int row = offset; row < end; row++) {
                JSONArray values = new JSONArray();
                for (int col : indices) {
                    if (col == -1) {
                        String label = rt.getLabel(row);
                        values.put(label == null || label.isEmpty() ? JSONObject.NULL : label);
                    } else {
                        double number = rt.getValueAsDouble(col, row);
                        if (Double.isFinite(number)) {
                            // Use the table's actual formatting (including per-column
                            // decimal places), but keep JSON numeric cells numeric.
                            values.put(new BigDecimal(rt.getStringValue(col, row)));
                        } else if (Double.isNaN(number)) {
                            Object entries = strings.get(Integer.valueOf(col));
                            Object value = entries instanceof List && row < ((List<?>)entries).size()
                                    ? ((List<?>)entries).get(row) : null;
                            values.put(value instanceof String ? value : JSONObject.NULL);
                        } else values.put(JSONObject.NULL);
                    }
                }
                rows.put(values);
            }
            if (end < total) result.put("next_offset", end);
        }
        return result;
    }

    private static Object field(ResultsTable rt, String name) throws Exception {
        Field field = ResultsTable.class.getDeclaredField(name);
        field.setAccessible(true);
        return field.get(rt);
    }

    private static Hashtable<?, ?> strings(ResultsTable rt) throws Exception {
        Object value = field(rt, "stringColumns");
        if (value == null) return new Hashtable<Object, Object>();
        if (!(value instanceof Hashtable)) throw new IllegalStateException("Unexpected ResultsTable.stringColumns type");
        return (Hashtable<?, ?>)value;
    }
}
