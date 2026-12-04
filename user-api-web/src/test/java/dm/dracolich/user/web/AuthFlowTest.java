package dm.dracolich.user.web;

import dm.dracolich.forge.response.DmdResponse;
import dm.dracolich.user.web.entity.RefreshTokenEntity;
import dm.dracolich.user.web.service.EmailService;
import dm.dracolich.user.web.support.EmbeddedMongo;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.mongodb.core.ReactiveMongoTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.Key;
import java.security.KeyPair;
import java.security.interfaces.ECPublicKey;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The flows that guard every account, through the whole service on a real port: its security chain, a
 * real MongoDB, and mail that is captured and never sent. The keys are made here. The lifetimes are
 * not the defaults, so a test that passes shows they come from the configuration.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "management.server.port=0",
        "jwt.access-token-expiration=321",
        "jwt.refresh-token-expiration=54321"})
class AuthFlowTest {

    private static final String BASE = "/dracolich/user/api/v0";
    private static final String PASSWORD = "correct horse battery";
    private static final Duration WAIT = Duration.ofSeconds(10);
    private static final KeyPair KEYS = Jwts.SIG.ES384.keyPair().build();
    private static final AtomicInteger PLAYERS = new AtomicInteger();

    /** The confirmation token last mailed to each address. */
    private static final Map<String, String> CONFIRMATIONS = new ConcurrentHashMap<>();

    @TestConfiguration
    static class CapturedMail {
        @Bean
        @Primary
        EmailService capturedMail() {
            return new EmailService() {
                @Override
                public Mono<Void> sendConfirmationEmail(String to, String token) {
                    return Mono.fromRunnable(() -> CONFIRMATIONS.put(to, token));
                }

                @Override
                public Mono<Void> sendPasswordResetEmail(String to, String token, Duration lifetime) {
                    return Mono.empty();
                }

                @Override
                public Mono<Void> sendPasswordChangedEmail(String to) {
                    return Mono.empty();
                }
            };
        }
    }

    @DynamicPropertySource
    static void service(DynamicPropertyRegistry registry) throws IOException {
        String database = EmbeddedMongo.freshDatabase();
        registry.add("spring.mongodb.uri", EmbeddedMongo::uri);
        registry.add("spring.mongodb.database", () -> database);
        Path privateKey = pem("PRIVATE KEY", KEYS.getPrivate());
        Path publicKey = pem("PUBLIC KEY", KEYS.getPublic());
        registry.add("jwt.private-key", () -> "file:" + privateKey);
        registry.add("jwt.public-key", () -> "file:" + publicKey);
    }

    private static Path pem(String kind, Key key) throws IOException {
        Path file = Files.createTempFile("auth-flow", ".pem");
        file.toFile().deleteOnExit();
        return Files.writeString(file, "-----BEGIN " + kind + "-----\n"
                + Base64.getMimeEncoder().encodeToString(key.getEncoded()) + "\n-----END " + kind + "-----\n");
    }

    @LocalServerPort
    private int port;
    @Autowired
    private ReactiveMongoTemplate template;
    /** The service's own mapper, the one its controllers and its security answers are written with. */
    @Autowired
    private ObjectMapper objectMapper;

    private WebTestClient client;
    private String username;
    private String email;

    @BeforeEach
    void aNewPlayer() {
        client = WebTestClient.bindToServer().baseUrl("http://127.0.0.1:" + port + BASE).responseTimeout(WAIT).build();
        username = "player" + PLAYERS.incrementAndGet();
        email = username + "@example.com";
    }

    private record Answer(int status, JsonNode payload, String error) { }

    private Answer call(HttpMethod method, String path, Map<String, String> body, String accessToken) {
        var request = client.method(method).uri(path).contentType(MediaType.APPLICATION_JSON);
        if (accessToken != null) request.header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken);
        var result = (body != null ? request.bodyValue(body) : request).exchange().expectBody(String.class).returnResult();
        JsonNode envelope = JsonMapper.builder().build().readTree(result.getResponseBody());
        JsonNode errors = envelope.path("errors");
        return new Answer(result.getStatus().value(), envelope.path("payload"),
                errors.isArray() && !errors.isEmpty() ? errors.get(0).path("error").asString() : null);
    }

    private Answer post(String path, Map<String, String> body) {
        return call(HttpMethod.POST, path, body, null);
    }

    private Answer register() {
        return post("/auth/register", Map.of("email", email, "username", username, "password", PASSWORD, "displayName", "P"));
    }

    private Answer confirm() {
        return call(HttpMethod.GET, "/auth/confirm?token=" + CONFIRMATIONS.get(email), null, null);
    }

    private Answer login(String password) {
        return post("/auth/login", Map.of("username", username, "password", password));
    }

    private Answer refresh(String refreshToken) {
        return post("/auth/refresh", Map.of("refreshToken", refreshToken));
    }

    /** A player who registered, confirmed and signed in. The answer's payload has the tokens. */
    private JsonNode signedIn() {
        register();
        confirm();
        return login(PASSWORD).payload();
    }

    private static String text(JsonNode tokens, String field) {
        return tokens.path(field).asString();
    }

    @Test
    void registerConfirmAndLogIn_andTheTokenOpensTheAccount() {
        assertThat(register().status()).isEqualTo(201);
        assertThat(confirm().status()).isEqualTo(200);

        Answer login = login(PASSWORD);
        assertThat(login.status()).isEqualTo(200);

        Answer me = call(HttpMethod.GET, "/users/me", null, text(login.payload(), "accessToken"));
        assertThat(me.status()).isEqualTo(200);
        assertThat(text(me.payload(), "username")).isEqualTo(username);
        assertThat(call(HttpMethod.GET, "/users/me", null, null).status()).isEqualTo(401);
    }

    @Test
    void aWrongPasswordAndAnUnknownNameGetTheSameAnswer() {
        register();
        confirm();

        Answer wrong = login("not the password");
        assertThat(wrong.status()).isEqualTo(401);
        assertThat(wrong.error()).isEqualTo("DMD016");
        username = "nobody-at-all";
        Answer unknown = login(PASSWORD);
        assertThat(unknown.status()).isEqualTo(401);
        assertThat(unknown.error()).isEqualTo("DMD016");
    }

    @Test
    void loggingInBeforeConfirmingIsRefused() {
        register();

        Answer login = login(PASSWORD);
        assertThat(login.status()).isEqualTo(403);
        assertThat(login.error()).isEqualTo("DMD015");
        assertThat(login.payload().isNull()).isTrue();
    }

    @Test
    void confirmingTwiceIsToldApart() {
        register();
        confirm();
        assertThat(confirm().error()).isEqualTo("DMD051");
    }

    @Test
    void aTakenEmailOrNameIsRefused() {
        register();
        assertThat(register().error()).isEqualTo("DMD012");
        email = "another-" + email;
        Answer sameName = register();
        assertThat(sameName.status()).isEqualTo(409);
        assertThat(sameName.error()).isEqualTo("DMD013");
    }

    @Test
    void aRefreshGivesNewTokensAndTheOldOneStopsWorking() {
        String first = text(signedIn(), "refreshToken");

        Answer refreshed = refresh(first);
        assertThat(refreshed.status()).isEqualTo(200);
        String second = text(refreshed.payload(), "refreshToken");
        assertThat(second).isNotEqualTo(first);
        assertThat(call(HttpMethod.GET, "/users/me", null, text(refreshed.payload(), "accessToken")).status()).isEqualTo(200);

        Answer again = refresh(first);
        assertThat(again.status()).isEqualTo(401);
        assertThat(again.error()).isEqualTo("DMD017");
        assertThat(refresh(second).status()).isEqualTo(200);
    }

    @Test
    void loggingOutEndsTheRefreshToken() {
        String refreshToken = text(signedIn(), "refreshToken");

        assertThat(post("/auth/logout", Map.of("refreshToken", refreshToken)).status()).isEqualTo(200);

        assertThat(refresh(refreshToken).status()).isEqualTo(401);
    }

    @Test
    void theAccessTokenSaysWhoItIsAndLastsAsLongAsConfigured() {
        JsonNode tokens = signedIn();

        Claims claims = Jwts.parser().verifyWith((ECPublicKey) KEYS.getPublic()).build()
                .parseSignedClaims(text(tokens, "accessToken")).getPayload();

        String id = text(call(HttpMethod.GET, "/users/me", null, text(tokens, "accessToken")).payload(), "id");
        assertThat(id).isNotBlank();
        assertThat(claims.getSubject()).isEqualTo(id);
        assertThat(claims.get("username", String.class)).isEqualTo(username);
        assertThat(claims.get("accessLevel", String.class)).isEqualTo("COMMON_USER");
        assertThat(Duration.between(claims.getIssuedAt().toInstant(), claims.getExpiration().toInstant()))
                .isEqualTo(Duration.ofSeconds(321));
        assertThat(tokens.path("expiresIn").asLong()).isEqualTo(321);
    }

    /** JWT_REFRESH_EXPIRATION is jwt.refresh-token-expiration. */
    @Test
    void theRefreshTokenLastsAsLongAsConfiguredAndIsStoredHashed() {
        String refreshToken = text(signedIn(), "refreshToken");

        assertThat(template.findAll(RefreshTokenEntity.class).collectList().block(WAIT))
                .isNotEmpty()
                .allSatisfy(stored -> {
                    assertThat(Duration.between(stored.getIssuedAt(), stored.getExpiresAt())).isEqualTo(Duration.ofSeconds(54321));
                    assertThat(stored.getTokenHash()).isNotEqualTo(refreshToken);
                });
    }

    /** A call's whole envelope, read back with the service's own mapper. */
    private DmdResponse<Object> envelope(HttpMethod method, String path, Map<String, String> body, String bearer) {
        var request = client.method(method).uri(path).contentType(MediaType.APPLICATION_JSON);
        if (bearer != null) request.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearer);
        byte[] answer = (body != null ? request.bodyValue(body) : request).exchange()
                .expectBody().returnResult().getResponseBodyContent();
        return objectMapper.readValue(answer, new TypeReference<DmdResponse<Object>>() { });
    }

    /**
     * Up to forge 8.1.3 the token filter wrote this answer by hand, with no error code and a status that
     * Jackson 3 doesn't read back.
     */
    @Test
    void aBadTokenIsAFailureWithDmd055_readBackWithTheServicesOwnMapper() {
        client.get().uri("/users/me").header(HttpHeaders.AUTHORIZATION, "Bearer not.a.token")
                .exchange()
                .expectStatus().isUnauthorized()
                .expectHeader().valueEquals(HttpHeaders.WWW_AUTHENTICATE, "Bearer error=\"invalid_token\"");

        DmdResponse<Object> envelope = envelope(HttpMethod.GET, "/users/me", null, "not.a.token");
        assertThat(envelope.getSuccess()).isFalse();
        assertThat(envelope.getHttpStatus()).isEqualTo(org.springframework.http.HttpStatus.UNAUTHORIZED);
        assertThat(envelope.getErrors()).extracting(e -> e.getError()).containsExactly("DMD055");
    }

    /** Up to forge 8.1.3 a failure read back from JSON said it had succeeded. */
    @Test
    void failuresReadBackAsFailures() {
        register();
        confirm();

        DmdResponse<Object> wrongPassword = envelope(HttpMethod.POST, "/auth/login",
                Map.of("username", username, "password", "not the password"), null);
        assertThat(wrongPassword.getSuccess()).isFalse();
        assertThat(wrongPassword.getErrors()).extracting(e -> e.getError()).containsExactly("DMD016");

        // No token at all is answered by this service's own security chain, not by forge's filter.
        assertThat(envelope(HttpMethod.GET, "/users/me", null, null).getSuccess()).isFalse();
    }
}
