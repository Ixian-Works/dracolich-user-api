package dm.dracolich.user.web.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;

@Service
@RequiredArgsConstructor
@Slf4j
public class EmailServiceImpl implements EmailService {

    private final JavaMailSender mailSender;

    @Value("${app.confirmation-url}")
    private String confirmationUrl;

    @Value("${app.password-reset-url}")
    private String passwordResetUrl;

    @Value("${app.from-address}")
    private String fromAddress;

    @Override
    public Mono<Void> sendConfirmationEmail(String to, String confirmationToken) {
        return Mono.fromCallable(() -> {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromAddress);
            message.setTo(to);
            message.setSubject("Dracolich - Confirm your account");
            message.setText("""
                    Welcome to Dracolich!

                    Please confirm your account by clicking the link below:

                    %s?token=%s

                    This link will expire in 24 hours.

                    If you did not create this account, please ignore this email.
                    """.formatted(confirmationUrl, confirmationToken));
            mailSender.send(message);
            return true;
        }).subscribeOn(Schedulers.boundedElastic()).then();
    }

    // The words are Alia's, from Ixian-Works/dracolich-mtg-ui#49. Plain text, so its button is the link.
    @Override
    public Mono<Void> sendPasswordResetEmail(String to, String resetToken, Duration lifetime) {
        return send(to, "Reset your Dracolich password", """
                Choose a new password:

                %s?token=%s

                This link works once and lasts %s.

                If you didn't ask for this, ignore this email. Your password stays as it is.
                """.formatted(passwordResetUrl, resetToken, inWords(lifetime)));
    }

    @Override
    public Mono<Void> sendPasswordChangedEmail(String to) {
        return send(to, "Your Dracolich password was changed", """
                Your Dracolich password was changed, and every device was signed out.

                If this wasn't you, choose a new password with "Forgot password?" on the sign-in screen.
                """);
    }

    private Mono<Void> send(String to, String subject, String text) {
        return Mono.<Void>fromRunnable(() -> {
            SimpleMailMessage message = new SimpleMailMessage();
            message.setFrom(fromAddress);
            message.setTo(to);
            message.setSubject(subject);
            message.setText(text);
            mailSender.send(message);
        }).subscribeOn(Schedulers.boundedElastic());
    }

    /** "30 minutes", "1 hour", "90 minutes". */
    static String inWords(Duration lifetime) {
        long minutes = lifetime.toMinutes();
        boolean hours = minutes >= 60 && minutes % 60 == 0;
        long amount = hours ? minutes / 60 : minutes;
        return amount + (hours ? " hour" : " minute") + (amount == 1 ? "" : "s");
    }
}
