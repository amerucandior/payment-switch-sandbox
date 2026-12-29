package dev.mwirigi.switchsandbox.saf;

import java.util.List;

public record SafDlqPageView(
        List<SafDlqItemView> items,
        int limit,
        int offset,
        long total
) {
}
