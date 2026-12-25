package dev.codefight;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.util.*;

import static dev.codefight.Judge.Language;
import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Component
class ReplayPolicy {
    enum Kind { OPEN, EDIT, PASTE, UNDO, REDO, COMPOSE, HIDDEN, VISIBLE, PULSE, SUBMIT }
    record Event(int ms, Kind kind, Language lang, int at, int remove, String text) {
        int validate(int length, int previous) {
            if (kind == null || text == null || ms < previous || ms > 3_610_000
                    || text.length() > 65536 || text.contains("\r") || !validUtf16(text)) throw invalid();
            if (kind == Kind.OPEN) {
                if (lang == null || at != 0 || remove != 0) throw invalid();
                return text.length();
            }
            if (lang != null || length < 0 || at < 0 || at > length || remove < 0 || remove > length-at)
                throw invalid();
            if (switch (kind) {
                case EDIT, PASTE, UNDO, REDO, COMPOSE -> false;
                default -> at != 0 || remove != 0 || !text.isEmpty();
            }) throw invalid();
            int next = length-remove+text.length();
            if (next > 65536) throw invalid();
            return next;
        }
    }

    private static boolean validUtf16(String value) {
        return value.codePoints().noneMatch(c -> c >= 0xd800 && c <= 0xdfff);
    }

    static LobbyFailure invalid() {
        return new LobbyFailure(BAD_REQUEST,"Invalid replay operation");
    }

    record Solve(int seq, Language language, byte[] digest, long elapsed) {}
    private final Map<ProblemBank.Input,Map<Language,String>> starters;

    ReplayPolicy(ObjectMapper mapper) throws IOException {
        try (var input = new ClassPathResource("starters.json").getInputStream()) {
            starters = mapper.readValue(input, new TypeReference<>() {});
        }
    }

    // Evaluate only the prefix bound to the accepted attempt. Later edits cannot change the badge.
    String badge(List<Event> events, Solve solve, ProblemBank.Input input) {
        if (solve == null) return "NO_ACCEPTED_SOLVE";
        if (solve.seq < 3 || solve.seq > events.size() || events.getFirst().kind != Kind.OPEN
                || (events.get(1).kind != Kind.VISIBLE && events.get(1).kind != Kind.HIDDEN))
            return "UNVERIFIED";
        var drafts = new EnumMap<>(starters.get(input));
        Language lang = null;
        var model = new StringBuilder();
        int hidden = -1, last = 0, edits = 0;
        boolean outside = false;
        for (int i = 0; i < solve.seq; i++) {
            Event e = events.get(i);
            if (e.ms-last > (i == 0 ? 3000 : 10000)) return "UNVERIFIED";
            last = e.ms;
            if (hidden >= 0 && last-hidden > 10000) outside = true;
            switch (e.kind) {
                case OPEN -> {
                    if (lang != null) drafts.put(lang, model.toString());
                    lang = e.lang;
                    if (!e.text.equals(drafts.get(lang))) return "UNVERIFIED";
                    model = new StringBuilder(e.text);
                }
                case HIDDEN -> { if (hidden < 0) hidden = last; }
                case VISIBLE -> hidden = -1;
                case PASTE, EDIT, UNDO, REDO, COMPOSE -> {
                    if (e.kind == Kind.PASTE && e.text.length() > 80) outside = true;
                    if (e.kind == Kind.EDIT && e.text.length() > 80) return "UNVERIFIED";
                    model.replace(e.at, e.at+e.remove, e.text);
                    edits++;
                }
                default -> { }
            }
        }
        if (events.get(solve.seq-1).kind != Kind.SUBMIT || edits == 0 || lang != solve.language
                || Math.abs(solve.elapsed-last) > 3000 || !validUtf16(model.toString())
                || !Arrays.equals(Tokens.digest(model.toString()),solve.digest)) return "UNVERIFIED";
        return outside ? "OUTSIDE_POLICY" : "CLEAN_SOLVE";
    }
}
