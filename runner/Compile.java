import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

/** One trusted warm-up and exactly one contestant compilation per disposable container. */
public final class Compile {
    public static void main(String[] args) throws Exception {
        var compiler = ToolProvider.getSystemJavaCompiler();
        try (var files = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
            Path probe = Path.of("/tmp/Probe.java");
            Files.writeString(probe, """
                    import java.util.*;
                    class Probe {
                        public static void main(String[] args) {
                            Scanner in = new Scanner(System.in);
                            List<Integer> data = new ArrayList<>();
                            while (in.hasNextInt()) data.add(in.nextInt());
                            System.out.println(data.size());
                        }
                    }
                    """);
            var options = List.of("-proc:none","--release","21","-implicit:none");
            if (!compiler.getTask(null, files, null, options, null,
                    files.getJavaFileObjects(probe)).call()) throw new IllegalStateException("Warm-up failed");
            Files.delete(probe);
            Files.delete(Path.of("/tmp/Probe.class"));
            System.out.println("READY");
            System.out.flush();
            if (System.in.read() != 1) return;
            if (!compiler.getTask(null, files, null, options, null,
                    files.getJavaFileObjects(Path.of("/work/Main.java"))).call()) System.exit(1);
        }
    }
}
