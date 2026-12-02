package dm.dracolich.user.web.repository;

import dm.dracolich.user.web.entity.PasswordResetEntity;
import org.springframework.data.mongodb.repository.ReactiveMongoRepository;
import reactor.core.publisher.Mono;

public interface PasswordResetRepository extends ReactiveMongoRepository<PasswordResetEntity, String> {
    Mono<Void> deleteAllByUserId(String userId);
}
