package dev.codefight;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;

@Component
class WorkerKey {
    private static final Path LOCAL = Path.of(".local", "judge-token");
    private final byte[] expected;

    WorkerKey(@Value("${arena.worker-token}") String token, Environment env) throws IOException {
        if (token.isBlank() && env.matchesProfiles("local")) {
            Files.createDirectories(LOCAL.getParent());
            if (Files.notExists(LOCAL)) Files.writeString(LOCAL,Tokens.issue(),StandardOpenOption.CREATE_NEW);
            token = Files.readString(LOCAL).strip();
        }
        if (token.length()<32) throw new IllegalArgumentException("Configure ARENA_WORKER_TOKEN");
        expected = Tokens.digest("Bearer " + token);
    }

    boolean valid(String authorization) {
        return authorization != null && MessageDigest.isEqual(expected,Tokens.digest(authorization));
    }

    static String credential() throws IOException {
        String value = System.getenv("ARENA_WORKER_TOKEN");
        return value == null || value.isBlank() ? Files.readString(LOCAL).strip() : value;
    }
}
