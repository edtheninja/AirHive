package com.airhive.backend.provision;

import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

final class Plan {
    final JdbcTemplate db;
    final List<Runnable> actions = new ArrayList<>();
    int skipped;
    int conflicts;

    Plan(JdbcTemplate db) { this.db = db; }

    // Each query returns equality of immutable fields for every matching business key.
    void add(String key, Runnable action, String query, Object... params) {
        var matches = db.queryForList(query, Boolean.class, params);
        if (matches.isEmpty()) actions.add(action);
        else if (matches.size() == 1 && Boolean.TRUE.equals(matches.getFirst())) skipped++;
        else conflict(key);
    }

    void conflict(String key) {
        conflicts++;
        System.err.println("conflict=" + key + " review existing row or schedule");
    }

    void apply() {
        for (Runnable action : actions) action.run();
    }

    void report(boolean apply) {
        System.out.printf("planned=%d inserted=%d skipped=%d conflicting=%d invalid=0%n",
                actions.size(), apply && conflicts == 0 ? actions.size() : 0, skipped, conflicts);
    }
}
