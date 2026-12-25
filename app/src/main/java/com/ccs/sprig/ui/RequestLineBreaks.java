package com.ccs.sprig.ui;

import android.text.Editable;
import android.text.InputFilter;
import android.text.Spanned;
import android.text.TextWatcher;
import android.widget.EditText;

/**
 * Keeps CRLF whole while a request is edited. Keyboards type a bare LF and delete only the LF of a pair; both would silently
 * break a multipart body. A line break typed or pasted into a request takes the form of the line break before it, or of the
 * one after it when it is the first. Text that replaces everything, such as a loaded request, is left as it is.
 */
final class RequestLineBreaks implements InputFilter, TextWatcher {
    private int start = -1, inserted;
    private boolean removedFeed, repairing;
    private RequestLineBreaks() { }

    static void follow(EditText editor) {
        RequestLineBreaks breaks = new RequestLineBreaks();
        InputFilter[] present = editor.getFilters(), filters = new InputFilter[present.length + 1];
        // First, so that a length limit counts the text that is really inserted.
        filters[0] = breaks;
        System.arraycopy(present, 0, filters, 1, present.length);
        editor.setFilters(filters);
        editor.addTextChangedListener(breaks);
    }

    @Override public CharSequence filter(CharSequence source, int from, int to, Spanned dest, int dstart, int dend) {
        if (repairing) return null;
        boolean feed = false;
        for (int i = from; i < to && !feed; i++) feed = bare(source, i, from);
        if (!feed || !crlfAround(dest, dstart, dend)) return null;
        StringBuilder text = new StringBuilder(to - from + 16);
        for (int i = from; i < to; i++) { if (bare(source, i, from)) text.append('\r'); text.append(source.charAt(i)); }
        return text;
    }
    private static boolean bare(CharSequence text, int at, int from) { return text.charAt(at) == '\n' && (at == from || text.charAt(at - 1) != '\r'); }
    private static boolean crlfAround(CharSequence text, int start, int end) {
        for (int i = start - 1; i >= 0; i--) if (text.charAt(i) == '\n') return i > 0 && text.charAt(i - 1) == '\r';
        for (int i = end; i < text.length(); i++) if (text.charAt(i) == '\n') return i > 0 && text.charAt(i - 1) == '\r';
        return false;
    }

    /** Remembers an edit that starts between CR and LF. */
    @Override public void beforeTextChanged(CharSequence text, int at, int count, int after) {
        if (repairing) return;
        boolean between = at > 0 && at < text.length() && text.charAt(at - 1) == '\r' && text.charAt(at) == '\n';
        start = between ? at : -1; removedFeed = count > 0; inserted = after;
    }
    @Override public void onTextChanged(CharSequence text, int at, int before, int count) { }
    @Override public void afterTextChanged(Editable text) {
        int at = start; start = -1;
        if (repairing || at < 0 || at > text.length() || at < text.length() && text.charAt(at) == '\n') return;
        repairing = true;
        try {
            // The LF is gone: so is the line break. Text typed inside the pair belongs before it.
            if (!removedFeed) text.insert(at + inserted, "\r");
            text.delete(at - 1, at);
        } finally { repairing = false; }
    }
}
