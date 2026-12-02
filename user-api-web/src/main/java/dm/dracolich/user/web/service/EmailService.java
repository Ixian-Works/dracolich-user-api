package dm.dracolich.user.web.service;

import reactor.core.publisher.Mono;

import java.time.Duration;

public interface EmailService {
    Mono<Void> sendConfirmationEmail(String to, String confirmationToken);

    Mono<Void> sendPasswordResetEmail(String to, String resetToken, Duration lifetime);

    /** Tells the player their password changed and every device was signed out. */
    Mono<Void> sendPasswordChangedEmail(String to);
}
