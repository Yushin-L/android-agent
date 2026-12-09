package dev.androidagent.probe;

import java.util.ArrayList;
import java.util.List;

/** Column bands retain the first column as a row key instead of flattening a table. */
public final class WidgetTable {
    private WidgetTable() {}

    public static int[][] columnGroups(int columns, int widthDp, float fontScale) {
        if (columns <= 0) return new int[0][];
        float scale = Float.isNaN(fontScale) ? 1f : Math.max(1f, fontScale);
        int capacity = Math.max(2, Math.min(3, (int)((widthDp - 26) / (72 * scale + 16))));
        if (columns <= capacity) {
            int[] all = new int[columns];
            for (int i = 0; i < columns; i++) all[i] = i;
            return new int[][] {all};
        }
        List<int[]> groups = new ArrayList<>();
        for (int start = 1; start < columns; start += capacity - 1) {
            int count = Math.min(capacity - 1, columns - start);
            int[] group = new int[count + 1];
            for (int i = 0; i < count; i++) group[i + 1] = start + i;
            groups.add(group);
        }
        return groups.toArray(new int[groups.size()][]);
    }

    /** Worst case: two-column bands, including repeated first-column cells. */
    public static int expandedCells(int columns) {
        return columns <= 1 ? Math.max(0, columns) : (columns - 1) * 2;
    }
}
