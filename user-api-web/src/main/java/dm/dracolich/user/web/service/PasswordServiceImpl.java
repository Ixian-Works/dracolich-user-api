package dm.dracolich.user.web.service;

import dm.dracolich.forge.error.ApiError;
import dm.dracolich.forge.exception.ResponseException;
import dm.dracolich.forge.security.Principal;
import dm.dracolich.forge.security.ReactiveSecurityContextUtil;
import dm.dracolich.user.dto.AccountStatusEnum;
import dm.dracolich.user.dto.ErrorCodes;
import dm.dracolich.user.dto.auth.AuthResponse;
import dm.dracolich.user.dto.auth.ChangePasswordRequest;
import dm.dracolich.user.dto.auth.ResetPasswordRequest;
import dm.dracolich.user.web.config.AccountSettings;
import dm.dracolich.user.web.entity.PasswordResetEntity;
import dm.dracolich.user.web.entity.UserEntity;
import dm.dracolich.user.web.repository.PasswordResetRepository;
import dm.dracolich.user.web.repository.RefreshTokenRepository;
import dm.dracolich.user.web.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;

/**
 * Forgotten, reset and changed passwords, and the confirmation email sent again.
 *
 * <p><b>The same answer and time for any address.</b> {@link #forgot} and {@link #resendConfirmation}
 * answer at once with a fixed sentence. The lookup, the limit and the email happen afterwards, in the
 * background, so neither the answer nor how long it takes depends on whether the address has an
 * account. A failure there is logged and never reaches the caller.</p>
 *
 * <p><b>Sessions.</b> A reset or a change deletes every refresh token of the account. An access token
 * already issued can't be taken back and works until it expires (15 minutes by default).</p>
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PasswordServiceImpl implements PasswordService {

    static final String FORGOT_ANSWER = "If an account uses that address, a link to choose a new password is on its way.";
    static final String RESEND_ANSWER = "If an account with that address is waiting to be confirmed, a new link is on its way.";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final RefreshTokenRepository refreshTokens;
    private final PasswordResetRepository resets;
    private final ReactiveMongoTemplate mongoTemplate;
    private final EmailLimit emailLimit;
    private final EmailService emails;
    private final JwtService jwtService;
    private final AuthService authService;
    private final PasswordEncoder passwordEncoder;
    private final AccountSettings settings;

    @Override
    public Mono<String> forgot(String email) {
        return Mono.fromSupplier(() -> {
            inBackground("password reset email", sendResetLink(email));
            return FORGOT_ANSWER;
        });
    }

    @Override
    public Mono<String> resendConfirmation(String email) {
        return Mono.fromSupplier(() -> {
            inBackground("confirmation email", sendConfirmationAgain(email));
            return RESEND_ANSWER;
        });
    }

    Mono<Void> sendResetLink(String email) {
        return byEmail(email, AccountStatusEnum.ACTIVE)
                .filterWhen(user -> emailLimit.take(user.getId(), EmailLimit.Kind.PASSWORD_RESET))
                .flatMap(user -> {
                    String token = newToken();
                    Instant now = Instant.now();
                    return resets.save(PasswordResetEntity.builder()
                                    .userId(user.getId())
                                    .tokenHash(TokenHash.of(token))
                                    .createdAt(now)
                                    .expiresAt(now.plus(settings.getResetLinkLifetime()))
                                    .build())
                            .then(emails.sendPasswordResetEmail(user.getEmail(), token, settings.getResetLinkLifetime()));
                });
    }

    Mono<Void> sendConfirmationAgain(String email) {
        return byEmail(email, AccountStatusEnum.PENDING_CONFIRMATION)
                .filterWhen(user -> emailLimit.take(user.getId(), EmailLimit.Kind.CONFIRMATION))
                .flatMap(user -> emails.sendConfirmationEmail(user.getEmail(),
                        jwtService.generateConfirmationToken(user.getId())));
    }

    @Override
    public Mono<String> reset(ResetPasswordRequest request) {
        return Mono.defer(() -> {
            if (request.token() == null || request.token().isBlank()) {
                return Mono.error(refusal(ErrorCodes.DMD052));
            }
            // The password first, so a refused one doesn't use up the link.
            PasswordRules.check(request.password());
            Instant now = Instant.now();
            Query unused = Query.query(Criteria.where("tokenHash").is(TokenHash.of(request.token()))
                    .and("usedAt").is(null)
                    .and("expiresAt").gt(now));
            // One atomic write uses the link, so two requests can't both.
            return mongoTemplate.findAndModify(unused, new Update().set("usedAt", now), PasswordResetEntity.class)
                    .flatMap(link -> users.findById(link.getUserId()))
                    .filter(user -> user.getAccountStatus() == AccountStatusEnum.ACTIVE)
                    .switchIfEmpty(Mono.error(() -> refusal(ErrorCodes.DMD052)))
                    .flatMap(user -> setPassword(user, request.password()))
                    .thenReturn("Your password is changed. Every device was signed out.");
        });
    }

    @Override
    public Mono<AuthResponse> change(ChangePasswordRequest request) {
        return ReactiveSecurityContextUtil.getPrincipal()
                .filter(Principal::isUser)
                .flatMap(principal -> users.findById(principal.id()))
                .filter(user -> user.getAccountStatus() == AccountStatusEnum.ACTIVE)
                .switchIfEmpty(Mono.error(() -> new ResponseException("Authentication required.",
                        List.of(), HttpStatus.UNAUTHORIZED)))
                .flatMap(user -> matches(request.currentPassword(), user)
                        .flatMap(matches -> {
                            if (!matches) return Mono.error(refusal(ErrorCodes.DMD053));
                            PasswordRules.check(request.newPassword());
                            return setPassword(user, request.newPassword());
                        }))
                .flatMap(authService::startSession);
    }

    /** Saves the password, ends every session and every other reset link, and tells the player by email. */
    private Mono<UserEntity> setPassword(UserEntity user, String password) {
        return Mono.fromCallable(() -> passwordEncoder.encode(password))
                .subscribeOn(Schedulers.boundedElastic())
                .flatMap(hash -> {
                    user.setPassword(hash);
                    if (user.getMetadata() != null) user.getMetadata().setUpdatedAt(Instant.now());
                    return users.save(user);
                })
                .flatMap(saved -> refreshTokens.deleteAllByUserId(saved.getId())
                        .then(resets.deleteAllByUserId(saved.getId()))
                        .thenReturn(saved))
                .doOnNext(saved -> inBackground("password changed email",
                        emails.sendPasswordChangedEmail(saved.getEmail())));
    }

    private Mono<Boolean> matches(String password, UserEntity user) {
        if (password == null) return Mono.just(false);
        return Mono.fromCallable(() -> passwordEncoder.matches(password, user.getPassword()))
                .subscribeOn(Schedulers.boundedElastic());
    }

    private Mono<UserEntity> byEmail(String email, AccountStatusEnum status) {
        if (email == null || email.isBlank()) return Mono.empty();
        return users.findByEmail(email.trim()).filter(user -> user.getAccountStatus() == status);
    }

    private static void inBackground(String what, Mono<Void> work) {
        work.subscribeOn(Schedulers.boundedElastic())
                .subscribe(unused -> {}, error -> log.error("Could not send the {}", what, error));
    }

    private static String newToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static ResponseException refusal(ErrorCodes code) {
        return new ResponseException(code.getMessage(), List.of(new ApiError(code)), HttpStatus.BAD_REQUEST);
    }
}
