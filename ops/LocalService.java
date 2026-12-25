// Only used by the Windows launcher. Closing its private stdin pipe runs the
// normal Spring and DockerPool JVM shutdown hooks, even if the launcher exits.
class LocalService {
    public static void main(String[] args) throws Exception {
        Thread.ofPlatform().daemon().name("local-launcher").start(() -> {
            try {
                while (System.in.read() != -1) { /* Wait for the launcher. */ }
            } catch (java.io.IOException disconnected) {
                // A broken parent pipe also ends this local service.
            }
            System.exit(0);
        });
        org.springframework.boot.loader.launch.JarLauncher.main(args);
    }
}
