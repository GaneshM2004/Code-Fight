package dev.codefight;

import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static dev.codefight.Judge.*;
import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named="CHECK_SANDBOX",matches="1")
class DockerIT {
    private static DockerPool pool;

    @BeforeAll static void prepare() throws Exception {
        pool = new DockerPool();
        Assertions.assertTimeoutPreemptively(Duration.ofSeconds(65), () -> {
            while (!pool.ready()) Thread.sleep(100);
        });
    }

    @AfterAll static void shutdown() { if (pool != null) pool.close(); }

    private Result run(Language language, String code, Signal expected) throws Exception {
        long start = System.nanoTime();
        var result = pool.execute(language, code.getBytes(StandardCharsets.UTF_8), "42\n", ignored -> {});
        System.out.printf("%s %s %dms CPU=%dus peak=%d bytes%n", language, result.status(),
                (System.nanoTime()-start)/1000000, result.cpu(), result.peak());
        assertThat(result.status()).as(result.diagnostic()).isEqualTo(expected);
        if (expected == Signal.OUTPUT)
            assertThat(new String(result.data(),StandardCharsets.US_ASCII).strip()).isEqualTo("42");
        return result;
    }

    @Test void sharedStartersHandleGeneratedWindowBatch() throws Exception {
        var batch=new ProblemBank("a fixed local key for sandbox tests")
                .generate(new java.util.UUID(12,34),"peak-v2",ProblemBank.Generator.WINDOW);
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        try (var input=getClass().getResourceAsStream("/starters.json")) {
            var starters=mapper.readTree(input);
            for (var language:Language.values()) {
                String starter=starters.get("ARRAY_K").get(language.name()).textValue();
                String loop="""
                        long long best = -10000000000000LL, sum = 0;
                        for (int i = 0; i < n; i++) {
                            sum += a[i];
                            if (i >= k) sum -= a[i-k];
                            if (i >= k-1 && sum > best) best = sum;
                        }
                        return best;
                        """;
                String code=switch (language) {
                    case python3, pypy3 -> starter.replace("return 0",
                            "return max(sum(a[i:i+k]) for i in range(len(a)-k+1))");
                    case java21 -> starter.replace("return 0L;",loop.replace("long long","long")
                            .replace("LL","L").replace("i < n","i < a.length"));
                    case cpp20 -> starter.replace("return 0;", "int n = a.size();\n"+loop);
                    case c -> starter.replaceFirst("return 0;",loop);
                };
                var result=pool.execute(language,code.getBytes(StandardCharsets.UTF_8),stdin(batch),ignored->{});
                assertThat(compare(batch,result)).as("%s %s",language,result.diagnostic())
                        .isEqualTo(new Score(10,"AC"));
            }
        }
    }

    @Test void additionalStarterFormatsConsumeCompleteBatches() throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        var bank=new ProblemBank("a fixed local key for sandbox tests");
        try (var input=getClass().getResourceAsStream("/starters.json")) {
            var starters=mapper.readTree(input);
            for (var kind : java.util.List.of(ProblemBank.Input.ARRAY,ProblemBank.Input.STRING,ProblemBank.Input.STRING_K)) {
                var generator=switch (kind) {
                    case STRING -> ProblemBank.Generator.DISTINCT;
                    case STRING_K -> ProblemBank.Generator.EXACT;
                    default -> ProblemBank.Generator.MINIMA;
                };
                var batch=bank.generate(new java.util.UUID(12,34),"test",generator,kind);
                // Return n + (optional k) + first value. This detects missing or misaligned input.
                for (var language:Language.values()) {
                    String starter=starters.get(kind.name()).get(language.name()).asText();
                    String length=switch (language) {
                        case c -> "n";
                        case cpp20 -> kind.text() ? "(int)s.size()" : "(int)a.size()";
                        case java21 -> kind.text() ? "s.length()" : "a.length";
                        case python3,pypy3 -> kind.text() ? "len(s)" : "len(a)";
                    };
                    String first=kind.text() ? switch(language) {
                        case java21 -> "s.charAt(0)-97";
                        case c,cpp20 -> "s[0]-97";
                        case python3,pypy3 -> "ord(s[0])-97";
                    } : "a[0]";
                    String code=starter.replaceFirst("return 0L?", "return "+length+"+"+first+(kind.parameter()?"+k":""));
                    var result=pool.execute(language,code.getBytes(StandardCharsets.UTF_8),stdin(batch),ignored->{});
                    assertThat(result.status()).as("%s %s %s",kind,language,result.diagnostic()).isEqualTo(Signal.OUTPUT);
                    assertThat(new String(result.data(),StandardCharsets.US_ASCII).lines().toList())
                            .isEqualTo(batch.cases().stream().map(c->String.valueOf(c.values().length+c.k()+c.values()[0])).toList());
                }
            }
        }
    }

    @Test void nativeC() throws Exception {
        run(Language.c,"#include <stdio.h>\nint main(){int x;scanf(\"%d\",&x);printf(\"%d\\n\",x);}",Signal.OUTPUT);
    }

    @Test void cpp20() throws Exception {
        run(Language.cpp20,"#include <bits/stdc++.h>\nint main(){int x;std::cin>>x;std::cout<<x;}",Signal.OUTPUT);
        assertThat(run(Language.cpp20,"invalid c++",Signal.CE).diagnostic()).isNotBlank();
    }

    @Test void java21() throws Exception {
        run(Language.java21,"public class Main {public static void main(String[] args){System.out.println(new java.util.Scanner(System.in).nextInt());}}",Signal.OUTPUT);
        assertThat(run(Language.java21,"public class Main { invalid }",Signal.CE).diagnostic()).contains("Main.java");
    }

    @Test void interpreters() throws Exception {
        run(Language.python3,"print(input())",Signal.OUTPUT);
        run(Language.pypy3,"print(input())",Signal.OUTPUT);
        run(Language.python3,"if",Signal.CE);
        run(Language.python3,"raise ValueError()",Signal.RE);
    }

    @Test void executionBudgets() throws Exception {
        run(Language.python3,"while True: pass",Signal.TLE);
        run(Language.python3,"import time; time.sleep(8)",Signal.TLE);
        run(Language.python3,"print('a'*300000)",Signal.OLE);
        run(Language.python3,"a=bytearray(300*1024*1024)",Signal.MLE);
    }

    @Test void capsThreadsAcrossTheSandbox() throws Exception {
        run(Language.python3,"""
                import threading
                gate = threading.Event()
                threads = []
                try:
                    for i in range(66):
                        t = threading.Thread(target=gate.wait)
                        t.start()
                        threads.append(t)
                except RuntimeError:
                    assert 0 < len(threads) < 64
                    assert int(open('/sys/fs/cgroup/pids.current').read()) == 64
                    print(42)
                finally:
                    gate.set()
                """,Signal.OUTPUT);
    }

    @Test void warmTimings() throws Exception {
        int runs = Integer.getInteger("judge.samples",1);
        for (Language language : Language.values()) {
            String code = switch (language) {
                case c -> "#include <stdio.h>\nint main(){int x;scanf(\"%d\",&x);printf(\"%d\",x);}";
                case cpp20 -> "#include <bits/stdc++.h>\nint main(){int x;std::cin>>x;std::cout<<x;}";
                case java21 -> "public class Main {public static void main(String[] args){System.out.println(new java.util.Scanner(System.in).nextInt());}}";
                case python3,pypy3 -> "print(int(input()))";
            };
            for (int n=0;n<runs;n++) {
                long deadline = System.nanoTime()+Duration.ofSeconds(30).toNanos();
                while (!pool.ready() && System.nanoTime()<deadline) Thread.sleep(100);
                assertThat(pool.ready()).isTrue();
                long start = System.nanoTime();
                var result = run(language, code, Signal.OUTPUT);
                System.out.printf("warm,%s,%d,%d,%d%n", language, (System.nanoTime()-start)/1000000,
                        result.cpu(), result.peak());
            }
        }
    }

    @Test void isolationAndFreshScratch() throws Exception {
        run(Language.python3,"""
                import os, socket
                assert os.getuid()==65532
                assert not os.path.exists('/var/run/docker.sock')
                assert open('/sys/fs/cgroup/pids.max').read().strip()=='64'
                assert set(os.listdir('/sys/class/net'))=={'lo'}
                try: socket.socket()
                except PermissionError: pass
                else: raise AssertionError()
                try: open('/test.txt','w')
                except OSError: pass
                else: raise AssertionError()
                open('/tmp/previous','w').close()
                print(42)
                """,Signal.OUTPUT);
        run(Language.python3,"import os; assert not os.path.exists('/tmp/previous'); print(42)",Signal.OUTPUT);
    }
}
