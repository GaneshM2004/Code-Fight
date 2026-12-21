package dev.codefight;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class CodeFightApplication {
    public static void main(String[] args) throws Exception {
        if (args.length == 1 && args[0].equals("judge")) {
            JudgeWorker.run();
            return;
        }
        SpringApplication.run(CodeFightApplication.class, args);
    }
}
