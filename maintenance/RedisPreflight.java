package airhive.maintenance;

import com.airhive.backend.BackendApplication;
import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;

/** Exercise the JAR's own Lettuce and Netty stack before opening an import transaction. */
public final class RedisPreflight {
    private RedisPreflight() {}

    public static void main(String[] args) {
        if (args.length != 1 || !"provision".equals(args[0])
                || !"apply".equals(System.getenv("AIRHIVE_IMPORT_MODE"))) {
            throw new IllegalArgumentException("Expected approved apply");
        }
        var uri = RedisURI.create(System.getenv("AIRHIVE_REDIS_HOST"),
                Integer.parseInt(System.getenv("AIRHIVE_REDIS_PORT")));
        var client = RedisClient.create(uri);
        try (var connection = client.connect()) {
            if (!"PONG".equals(connection.sync().ping())) {
                throw new IllegalStateException("Unexpected Redis reply");
            }
        } finally {
            client.shutdown();
        }
        System.out.println("Redis preflight passed");
        BackendApplication.main(args);
    }
}
