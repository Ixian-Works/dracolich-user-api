package dm.dracolich.user.web.service;

import dm.dracolich.user.web.config.AccountSettings;
import lombok.RequiredArgsConstructor;
import org.bson.Document;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.time.Instant;

/**
 * How often an account email can be asked for: once per {@code email-wait} and {@code emails-per-day}
 * times a day, per account and kind of email. One document per account and kind in
 * {@code email_limits}, and every step is a single atomic write, so requests sent at the same moment
 * can't get past it together. A TTL index removes a document two days after its day began.
 */
@Component
@RequiredArgsConstructor
public class EmailLimit {

    public enum Kind { CONFIRMATION, PASSWORD_RESET }

    public static final String COLLECTION = "email_limits";
    private static final Duration DAY = Duration.ofDays(1);

    private final ReactiveMongoTemplate mongoTemplate;
    private final AccountSettings settings;

    /** Counts one email of this kind to the account. Emits whether it may be sent. */
    public Mono<Boolean> take(String userId, Kind kind) {
        String id = kind + ":" + userId;
        Instant now = Instant.now();
        Instant dayAgo = now.minus(DAY);

        // A day that is over starts again.
        Mono<Boolean> newDay = changed(Query.query(Criteria.where("_id").is(id).and("dayStart").lte(dayAgo)),
                new Update().set("dayStart", now).set("lastSent", now).set("count", 1));
        // Within the day: long enough since the last, and not too many yet.
        Mono<Boolean> sameDay = changed(Query.query(Criteria.where("_id").is(id)
                        .and("dayStart").gt(dayAgo)
                        .and("lastSent").lte(now.minus(settings.getEmailWait()))
                        .and("count").lt(settings.getEmailsPerDay())),
                new Update().set("lastSent", now).inc("count", 1));
        // The first one. A document already there means the limit refused it above.
        Mono<Boolean> first = mongoTemplate.insert(new Document("_id", id)
                        .append("dayStart", now).append("lastSent", now).append("count", 1), COLLECTION)
                .thenReturn(true)
                .onErrorResume(DuplicateKeyException.class, e -> Mono.just(false));

        return newDay.flatMap(done -> done ? Mono.just(true) : sameDay)
                .flatMap(done -> done ? Mono.just(true) : first);
    }

    private Mono<Boolean> changed(Query query, Update update) {
        return mongoTemplate.updateFirst(query, update, COLLECTION).map(result -> result.getModifiedCount() > 0);
    }
}
