import java.nio.file.Files;
import java.nio.file.Path;

/** Runs the Kafka entry point with a private, per-launch shutdown request. */
class KafkaLifecycle {
    public static void main(String[] args) throws Exception {
        if (Runtime.version().feature() != 21) {
            throw new IllegalStateException("JARVIS Kafka requires Java 21.");
        }
        boolean verify = args.length == 1 && args[0].equals("--verify-launcher");
        if (!verify && args.length != 3) {
            throw new IllegalArgumentException("Expected configuration and shutdown request arguments.");
        }
        var kafka = Class.forName("kafka.Kafka").getMethod("main", String[].class);
        if (verify) {
            return;
        }
        Path request = Path.of(args[1]);
        Thread shutdown = new Thread(() -> {
            while (true) {
                try {
                    Thread.sleep(500);
                    if (Files.isRegularFile(request) && Files.size(request) <= 64
                            && Files.readString(request).equals(args[2])) {
                        // Kafka installs a JVM shutdown hook to stop and await the server.
                        System.exit(0);
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (java.io.IOException e) {
                    // An incomplete or unreadable request can be retried.
                }
            }
        }, "jarvis-kafka-shutdown");
        shutdown.setDaemon(true);
        shutdown.start();
        kafka.invoke(null, (Object) new String[] { args[0] });
    }
}
