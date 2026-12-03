package dm.dracolich.user.web.support;

import com.mongodb.reactivestreams.client.MongoClient;
import com.mongodb.reactivestreams.client.MongoClients;
import de.flapdoodle.commons.reverse.TransitionWalker;
import de.flapdoodle.commons.reverse.transitions.Start;
import de.flapdoodle.embed.mongo.distribution.Version;
import de.flapdoodle.embed.mongo.transitions.Mongod;
import de.flapdoodle.embed.mongo.transitions.RunningMongodProcess;
import de.flapdoodle.embed.process.io.ProcessOutput;
import dm.dracolich.user.web.repository.UserRepository;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.repository.config.EnableReactiveMongoRepositories;

/** One real mongod for the whole test run, started without Docker. Each call gets a fresh database. */
public final class EmbeddedMongo {

    private static TransitionWalker.ReachedState<RunningMongodProcess> process;
    private static int databaseCounter;

    private EmbeddedMongo() {
    }

    /** The address of the running mongod, for a test that starts the whole service. */
    public static synchronized String uri() {
        if (process == null) {
            process = Mongod.instance()
                    .withProcessOutput(Start.to(ProcessOutput.class).initializedWith(ProcessOutput.silent()))
                    .start(Version.Main.V7_0);
            Runtime.getRuntime().addShutdownHook(new Thread(() -> process.close()));
        }
        var address = process.current().getServerAddress();
        return "mongodb://" + address.getHost() + ":" + address.getPort();
    }

    /** The name of a database no other test uses. */
    public static synchronized String freshDatabase() {
        return "user_test_" + (++databaseCounter);
    }

    /** A Spring context with the repositories, on a fresh database. Close it after the test. */
    public static synchronized AnnotationConfigApplicationContext freshContext() {
        Config.uri = uri();
        Config.database = freshDatabase();
        return new AnnotationConfigApplicationContext(Config.class);
    }

    // No @Configuration: a test that starts the whole service would find it and have two of each repository.
    @EnableReactiveMongoRepositories(basePackageClasses = UserRepository.class)
    static class Config {
        static String uri;
        static String database;

        @Bean(destroyMethod = "close")
        MongoClient mongoClient() {
            return MongoClients.create(uri);
        }

        @Bean
        ReactiveMongoTemplate reactiveMongoTemplate(MongoClient client) {
            return new ReactiveMongoTemplate(client, database);
        }
    }
}
