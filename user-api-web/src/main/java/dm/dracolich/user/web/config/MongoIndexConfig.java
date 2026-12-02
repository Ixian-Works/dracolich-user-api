package dm.dracolich.user.web.config;

import jakarta.annotation.PostConstruct;
import dm.dracolich.user.dto.AccountStatusEnum;
import dm.dracolich.user.web.service.EmailLimit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import reactor.core.publisher.Mono;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Sort.Direction;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.index.Index;

import java.time.Duration;

@Slf4j
@Configuration
@RequiredArgsConstructor
public class MongoIndexConfig {

    static final String UNCONFIRMED_INDEX = "remove_unconfirmed_accounts";

    private final ReactiveMongoTemplate mongoTemplate;
    private final AccountSettings settings;

    @PostConstruct
    public void initIndexes() {
        mongoTemplate.indexOps("users")
                .createIndex(new Index().on("email", Direction.ASC).unique())
                .then(mongoTemplate.indexOps("users")
                        .createIndex(new Index().on("username", Direction.ASC).unique()))
                .then(mongoTemplate.indexOps("refresh_tokens")
                        .createIndex(new Index().on("tokenHash", Direction.ASC).unique()))
                .then(mongoTemplate.indexOps("refresh_tokens")
                        .createIndex(new Index().on("userId", Direction.ASC)))
                .then(mongoTemplate.indexOps("refresh_tokens")
                        .createIndex(new Index().on("expiresAt", Direction.ASC).expire(Duration.ZERO)))
                .then(ensureAccountIndexes())
                .subscribe(unused -> {}, error -> log.error("Could not create the indexes", error));
    }

    /** Reset links, email limits, and the removal of accounts never confirmed. */
    public Mono<Void> ensureAccountIndexes() {
        return mongoTemplate.indexOps("password_resets")
                .createIndex(new Index().on("tokenHash", Direction.ASC).unique())
                .then(mongoTemplate.indexOps("password_resets")
                        .createIndex(new Index().on("userId", Direction.ASC)))
                .then(mongoTemplate.indexOps("password_resets")
                        .createIndex(new Index().on("expiresAt", Direction.ASC).expire(Duration.ZERO)))
                .then(mongoTemplate.indexOps(EmailLimit.COLLECTION)
                        .createIndex(new Index().on("dayStart", Direction.ASC).expire(Duration.ofDays(2))))
                .then(ensureUnconfirmedRemoval());
    }

    /**
     * Removes an account still PENDING_CONFIRMATION once it is older than the setting. Confirming it
     * takes it out of the partial index, so a confirmed account is never removed. MongoDB refuses to
     * create an index again with another lifetime, so a changed setting drops it and makes it anew.
     */
    private Mono<Void> ensureUnconfirmedRemoval() {
        Index index = new Index().on("metadata.createdAt", Direction.ASC)
                .named(UNCONFIRMED_INDEX)
                .expire(settings.getUnconfirmedLifetime())
                .partial(PartialIndexFilter.of(Criteria.where("accountStatus")
                        .is(AccountStatusEnum.PENDING_CONFIRMATION.name())));
        var users = mongoTemplate.indexOps("users");
        return users.createIndex(index)
                .onErrorResume(DataAccessException.class, changed -> users.dropIndex(UNCONFIRMED_INDEX)
                        .then(users.createIndex(index)))
                .then();
    }
}