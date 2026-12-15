package com.asu.ysmrelay.client;

import com.asu.ysmrelay.net.msg.DataReply.Entry;
import java.util.List;
import java.util.Locale;

/** 待审记录按审核号和模型键定位。当前项被处理后，选择原位置的下一条或上一条。 */
final class RecordSelection {
    private List<Entry> all = List.of();
    private List<Entry> results = List.of();
    private int index;
    private int rows = 1;
    private String query = "";

    void replace(List<Entry> items) {
        all = List.copyOf(items);
        filter(true);
    }

    void search(String text) {
        query = text.strip().toLowerCase(Locale.ROOT);
        filter(false);
    }

    private void filter(boolean keepPlace) {
        var previous = current();
        results = query.isEmpty() ? all : all.stream().filter(item ->
            item.fileName().toLowerCase(Locale.ROOT).contains(query)
                || item.extra().toLowerCase(Locale.ROOT).contains(query)
                || item.modelId().toLowerCase(Locale.ROOT).contains(query)).toList();
        index = keepPlace ? Math.max(0, Math.min(index, results.size() - 1)) : 0;
        if (previous != null) {
            for (int i = 0; i < results.size(); i++) {
                var item = results.get(i);
                if (item.modelId().equals(previous.modelId()) && item.extra().equals(previous.extra())) {
                    index = i;
                    break;
                }
            }
        }
    }

    void rows(int count) {
        rows = Math.max(1, count);
    }

    /** 窗口变化时把当前行的全局序号换算成新页码。 */
    int resizedPage(int page, int previousRows, int nextRows) {
        return (int) (((long) page * previousRows + index) / Math.max(1, nextRows));
    }

    boolean select(int next) {
        if (next == index || next < 0 || next >= results.size()) {
            return false;
        }
        index = next;
        return true;
    }

    boolean move(int delta) {
        return select(Math.max(0, Math.min(results.size() - 1, index + delta)));
    }

    boolean turn(int delta) {
        return select((page() + delta) * rows);
    }

    Entry current() {
        return results.isEmpty() ? null : results.get(index);
    }

    int page() {
        return index / rows;
    }

    int pages() {
        return Math.max(1, (results.size() + rows - 1) / rows);
    }

    int start() {
        return page() * rows;
    }

    List<Entry> visible() {
        return results.subList(start(), Math.min(results.size(), start() + rows));
    }

    int size() {
        return results.size();
    }
}
