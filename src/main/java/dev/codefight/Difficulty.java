package dev.codefight;

import org.springframework.http.HttpStatus;

enum Difficulty {
    ANY(null), EASY(10), MEDIUM(30), HARD(60);

    // Any has no clock until the match selects a concrete task.
    final Integer minutes;
    Difficulty(Integer minutes) { this.minutes = minutes; }

    static Difficulty parse(String input) {
        if (input == null) return ANY;
        try { return valueOf(input); }
        catch (IllegalArgumentException invalid) {
            throw new LobbyFailure(HttpStatus.BAD_REQUEST,"Choose Any, Easy, Medium or Hard");
        }
    }
}
