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
