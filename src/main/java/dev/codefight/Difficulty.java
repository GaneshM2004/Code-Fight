package dev.codefight;

import org.springframework.http.HttpStatus;

enum Difficulty {
    ANY, EASY, MEDIUM, HARD;

    static Difficulty parse(String input) {
        if (input == null) return ANY;
        try { return valueOf(input); }
        catch (IllegalArgumentException invalid) {
            throw new LobbyFailure(HttpStatus.BAD_REQUEST,"Choose Any, Easy, Medium or Hard");
        }
    }
}
