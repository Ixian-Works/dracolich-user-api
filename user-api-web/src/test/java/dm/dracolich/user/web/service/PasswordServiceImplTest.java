package dm.dracolich.user.web.service;

import dm.dracolich.forge.controller.ControllerAdvice;
import dm.dracolich.forge.security.JwtTokenValidator;
import dm.dracolich.user.dto.AccessLevelEnum;
import dm.dracolich.user.dto.AccountStatusEnum;
import dm.dracolich.user.dto.auth.AuthResponse;
import dm.dracolich.user.dto.auth.ChangePasswordRequest;
import dm.dracolich.user.dto.auth.ForgotPasswordRequest;
import dm.dracolich.user.dto.auth.LoginRequest;
import dm.dracolich.user.dto.auth.ResetPasswordRequest;
import dm.dracolich.user.web.config.AccountSettings;
import dm.dracolich.user.web.config.JwtConfig;
import dm.dracolich.user.web.config.MongoIndexConfig;
import dm.dracolich.user.web.config.SecurityConfig;
import dm.dracolich.user.web.controller.PasswordController;
import dm.dracolich.user.web.entity.MetadataEntity;
import dm.dracolich.user.web.entity.PasswordResetEntity;
import dm.dracolich.user.web.entity.UserEntity;
import dm.dracolich.user.web.repository.PasswordResetRepository;
import dm.dracolich.user.web.repository.RefreshTokenRepository;
import dm.dracolich.user.web.repository.UserRepository;
import dm.dracolich.user.web.support.EmbeddedMongo;
import io.jsonwebtoken.Jwts;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.server.WebFilterChainProxy;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Each password and confirmation flow over HTTP, through the service's own security chain, against a
 * real MongoDB. Only the mail server and the signing keys are stood in for.
 */
class PasswordServiceImplTest {

    private static final Duration WAIT = Duration.ofSeconds(20);
    private static final String OLD = "the old password";
    private static final String NEW = "a brand new password";

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(4);
    private final EmailService emails = mock(EmailService.class);
    private final JwtService jwt = mock(JwtService.class);
    private final AccountSettings settings = new AccountSettings();

    private AnnotationConfigApplicationContext context;
    private ReactiveMongoTemplate template;
    private UserRepository users;
    private AuthServiceImpl auth;
    private PasswordServiceImpl passwords;
    private WebTestClient client;

    @BeforeEach
    void setUp() {
        context = EmbeddedMongo.freshContext();
        template = context.getBean(ReactiveMongoTemplate.class);
        users = context.getBean(UserRepository.class);
        when(emails.sendPasswordResetEmail(anyString(), anyString(), any())).thenReturn(Mono.empty());
        when(emails.sendPasswordChangedEmail(anyString())).thenReturn(Mono.empty());
        when(emails.sendConfirmationEmail(anyString(), anyString())).thenReturn(Mono.empty());
        when(jwt.generateAccessToken(any())).thenReturn("access");
        when(jwt.generateRefreshToken()).thenAnswer(i -> UUID.randomUUID().toString());
        when(jwt.generateConfirmationToken(anyString())).thenReturn("confirm-me");

        RefreshTokenRepository refreshTokens = context.getBean(RefreshTokenRepository.class);
        JwtConfig lifetimes = new JwtConfig();
        lifetimes.setAccessTokenExpiration(900);
        lifetimes.setRefreshTokenExpiration(604800);
        auth = new AuthServiceImpl(users, refreshTokens, jwt, emails, encoder, lifetimes);
        passwords = service(users);
        JwtTokenValidator validator = token -> token.startsWith("good-")
                ? Mono.just(Jwts.claims().subject(token.substring(5)).build())
                : Mono.error(new IllegalArgumentException("bad token"));
        SecurityConfig security = new SecurityConfig();
        client = WebTestClient.bindToController(new PasswordController(passwords))
                .controllerAdvice(new ControllerAdvice())
                .webFilter(new WebFilterChainProxy(security.securityFilterChain(ServerHttpSecurity.http(),
                        security.jwtAuthenticationWebFilter(validator), JsonMapper.builder().build())))
                .configureClient().responseTimeout(WAIT).build();

        new MongoIndexConfig(template, settings).ensureAccountIndexes().block(WAIT);
        user("jace", AccountStatusEnum.ACTIVE);
        user("liliana", AccountStatusEnum.PENDING_CONFIRMATION);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    private PasswordServiceImpl service(UserRepository userRepository) {
        return new PasswordServiceImpl(userRepository, context.getBean(RefreshTokenRepository.class),
                context.getBean(PasswordResetRepository.class), template, new EmailLimit(template, settings),
                emails, jwt, auth, encoder, settings);
    }

    private void user(String name, AccountStatusEnum status) {
        users.save(UserEntity.builder().id(name).username(name).email(name + "@example.com")
                .password(encoder.encode(OLD)).accessLevel(AccessLevelEnum.COMMON_USER).accountStatus(status)
                .metadata(MetadataEntity.builder().createdAt(Instant.now()).updatedAt(Instant.now()).build())
                .build()).block(WAIT);
    }

    private AuthResponse login(String password) {
        return auth.login(new LoginRequest("jace", password)).block(WAIT);
    }

    private String emailedResetToken() {
        passwords.sendResetLink("jace@example.com").block(WAIT);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emails).sendPasswordResetEmail(eq("jace@example.com"), token.capture(), eq(Duration.ofMinutes(30)));
        return token.getValue();
    }

    private WebTestClient.ResponseSpec post(String path, Object body) {
        return client.post().uri(path).contentType(MediaType.APPLICATION_JSON).bodyValue(body).exchange();
    }

    private String answer(String path, String email) {
        return post(path, new ForgotPasswordRequest(email)).expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
    }

    private WebTestClient.ResponseSpec change(String current, String next) {
        return client.put().uri("/users/me/password").header(HttpHeaders.AUTHORIZATION, "Bearer good-jace")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(new ChangePasswordRequest(current, next)).exchange();
    }

    @Test
    void aForgottenPasswordIsResetFromTheEmailAloneAndEveryDeviceIsSignedOut() {
        AuthResponse phone = login(OLD);
        assertThat(answer("/auth/password/forgot", "jace@example.com")).isEqualTo(PasswordServiceImpl.FORGOT_ANSWER);
        ArgumentCaptor<String> token = ArgumentCaptor.forClass(String.class);
        verify(emails, timeout(10_000)).sendPasswordResetEmail(eq("jace@example.com"), token.capture(), any());
        // Only its hash is stored.
        assertThat(template.findAll(PasswordResetEntity.class).blockFirst(WAIT).getTokenHash())
                .isEqualTo(TokenHash.of(token.getValue())).isNotEqualTo(token.getValue());

        post("/auth/password/reset", new ResetPasswordRequest(token.getValue(), NEW)).expectStatus().isOk();

        assertThat(login(NEW).accessToken()).isEqualTo("access");
        assertThat(catchThrowable(() -> login(OLD))).hasMessageContaining("Invalid username or password");
        assertThat(catchThrowable(() -> auth.refresh(phone.refreshToken()).block(WAIT))).hasMessageContaining("refresh token");
        verify(emails, timeout(10_000)).sendPasswordChangedEmail("jace@example.com");
    }

    @Test
    void aLinkWorksOnceEvenWhenTwoRequestsUseItTogether() {
        String token = emailedResetToken();

        long succeeded = Flux.range(0, 6)
                .flatMap(i -> passwords.reset(new ResetPasswordRequest(token, NEW + i)).map(ok -> 1)
                        .onErrorResume(e -> Mono.just(0)))
                .reduce(0, Integer::sum).block(WAIT);

        assertThat(succeeded).isEqualTo(1);
    }

    @Test
    void anUnknownOrExpiredLinkIsDmd052AndARefusedPasswordDoesntUseTheLinkUp() {
        post("/auth/password/reset", new ResetPasswordRequest("never-sent", NEW)).expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors[0].error").isEqualTo("DMD052");
        String token = emailedResetToken();
        post("/auth/password/reset", new ResetPasswordRequest(token, "password123")).expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors[0].error").isEqualTo("DMD018");
        post("/auth/password/reset", new ResetPasswordRequest(token, NEW)).expectStatus().isOk();

        template.save(PasswordResetEntity.builder().userId("jace").tokenHash(TokenHash.of("late"))
                .expiresAt(Instant.now().minusSeconds(1)).build()).block(WAIT);
        post("/auth/password/reset", new ResetPasswordRequest("late", NEW)).expectStatus().isBadRequest()
                .expectBody().jsonPath("$.errors[0].error").isEqualTo("DMD052");
    }

    @Test
    void theAnswerIsTheSameForAnAddressWithNoAccountAndNothingIsSent() {
        for (String path : List.of("/auth/password/forgot", "/auth/confirm/resend")) {
            assertThat(answer(path, "nobody@example.com")).isEqualTo(answer(path, "jace@example.com"))
                    .isEqualTo(answer(path, "liliana@example.com"));
        }
        passwords.sendResetLink("nobody@example.com").block(WAIT);
        passwords.sendConfirmationAgain("nobody@example.com").block(WAIT);
        passwords.sendConfirmationAgain("jace@example.com").block(WAIT); // already confirmed

        verify(emails, never()).sendPasswordResetEmail(eq("nobody@example.com"), any(), any());
        verify(emails, never()).sendConfirmationEmail(eq("nobody@example.com"), any());
        verify(emails, never()).sendConfirmationEmail(eq("jace@example.com"), any());
    }

    @Test
    void theAnswerDoesntWaitForTheLookupSoItsTimeSaysNothing() {
        UserRepository stuck = mock(UserRepository.class);
        when(stuck.findByEmail(anyString())).thenReturn(Mono.never());
        PasswordServiceImpl service = service(stuck);

        assertThat(service.forgot("jace@example.com").block(Duration.ofSeconds(5))).isEqualTo(PasswordServiceImpl.FORGOT_ANSWER);
        assertThat(service.resendConfirmation("jace@example.com").block(Duration.ofSeconds(5))).isEqualTo(PasswordServiceImpl.RESEND_ANSWER);
    }

    @Test
    void anUnconfirmedPlayerGetsANewLink() {
        passwords.sendConfirmationAgain("liliana@example.com").block(WAIT);

        verify(emails).sendConfirmationEmail("liliana@example.com", "confirm-me");
    }

    @Test
    void emailsAreLimitedPerAccountEvenWhenAskedForTogether() {
        Flux.range(0, 10).flatMap(i -> passwords.sendConfirmationAgain("liliana@example.com")).blockLast(WAIT);
        verify(emails, times(1)).sendConfirmationEmail(anyString(), anyString());
    }

    @Test
    void atMostFiveADayThenAgainTheNextDay() {
        settings.setEmailWait(Duration.ZERO);
        EmailLimit limit = new EmailLimit(template, settings);
        List<Boolean> taken = Flux.range(0, 7).concatMap(i -> limit.take("liliana", EmailLimit.Kind.CONFIRMATION))
                .collectList().block(WAIT);
        assertThat(taken).containsExactly(true, true, true, true, true, false, false);
        assertThat(limit.take("liliana", EmailLimit.Kind.PASSWORD_RESET).block(WAIT)).isTrue(); // each kind apart

        template.save(new Document("_id", "CONFIRMATION:liliana").append("dayStart", Instant.now().minus(Duration.ofHours(25)))
                .append("lastSent", Instant.now().minus(Duration.ofHours(25))).append("count", 5), EmailLimit.COLLECTION).block(WAIT);
        assertThat(limit.take("liliana", EmailLimit.Kind.CONFIRMATION).block(WAIT)).isTrue();
    }

    @Test
    void changingThePasswordEndsEveryOtherSessionAndKeepsThisOne() {
        AuthResponse otherDevice = login(OLD);

        AuthResponse here = change(OLD, NEW).expectStatus().isOk().expectBody(AuthResponse.class).returnResult().getResponseBody();

        assertThat(catchThrowable(() -> auth.refresh(otherDevice.refreshToken()).block(WAIT))).hasMessageContaining("refresh token");
        assertThat(auth.refresh(here.refreshToken()).block(WAIT).accessToken()).isEqualTo("access");
        assertThat(login(NEW)).isNotNull();
        verify(emails, timeout(10_000)).sendPasswordChangedEmail("jace@example.com");
    }

    @Test
    void aWrongCurrentPasswordIsDmd053AndNoTokenIs401() {
        change("not it", NEW).expectStatus().isBadRequest().expectBody().jsonPath("$.errors[0].error").isEqualTo("DMD053");
        change(OLD, "short").expectStatus().isBadRequest().expectBody().jsonPath("$.errors[0].error").isEqualTo("DMD018");
        client.put().uri("/users/me/password").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(new ChangePasswordRequest(OLD, NEW)).exchange().expectStatus().isUnauthorized();
        assertThat(login(OLD)).isNotNull();
    }

    @Test
    void theRemovalIndexCoversOnlyUnconfirmedAccountsAndFollowsTheSetting() {
        assertThat(removalIndex().get("partialFilterExpression")).isEqualTo(new Document("accountStatus", "PENDING_CONFIRMATION"));
        assertThat(((Number) removalIndex().get("expireAfterSeconds")).longValue()).isEqualTo(Duration.ofDays(7).toSeconds());
        // What the filter compares with is what is stored.
        assertThat(template.findById("liliana", Document.class, "users").block(WAIT).getString("accountStatus")).isEqualTo("PENDING_CONFIRMATION");
        assertThat(template.findById("liliana", Document.class, "users").block(WAIT).get("metadata", Document.class).get("createdAt")).isNotNull();

        settings.setUnconfirmedLifetime(Duration.ofDays(3));
        new MongoIndexConfig(template, settings).ensureAccountIndexes().block(WAIT);
        assertThat(((Number) removalIndex().get("expireAfterSeconds")).longValue()).isEqualTo(Duration.ofDays(3).toSeconds());
    }

    private Document removalIndex() {
        return template.getCollection("users").flatMapMany(c -> Flux.from(c.listIndexes()))
                .filter(index -> "remove_unconfirmed_accounts".equals(index.getString("name"))).single().block(WAIT);
    }
}
