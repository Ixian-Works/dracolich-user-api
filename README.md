# dracolich-user-api

Authentication and user management service for the Dracolich platform. Built with Spring Boot 4 (WebFlux), MongoDB, and JWT (ES384).

## Prerequisites

- Java 25
- Maven 3.9+
- `~/.m2/settings-personal.xml` with GitHub Packages credentials (for `dm.dracolich.*` artifacts)
- MongoDB and an ES384 key pair (see [Key Generation](#key-generation)) — only if you intend to *run* it

## Build

```bash
mvn clean install -s ~/.m2/settings-personal.xml
```

## Running

The service is deployed to the `dracolich-dev` cluster and reached through
`https://dev.dracolich.app/dracolich/user/api/v0/`. Backend changes reach it through the CI pipeline
(see the workspace `CLAUDE.md`), so `mvn clean install` is the verification step for code work.

Running it locally is expected when developing a feature or chasing a bug here. Create an uncommitted
`user-api-web/src/main/resources/application-local.yml` and run with `SPRING_PROFILES_ACTIVE=local`;
`application-dev.yml.example` is a starting point. Both the local config and the keys are gitignored
and must stay that way — **never commit local config or a private key**.

The keys are not in the repo, so generate a pair first (see [Key Generation](#key-generation)) and
either set `jwt.private-key` / `jwt.public-key` in your local config or drop the files in
`user-api-web/src/main/resources/keys/`.

Swagger UI: `http://<host>/dracolich/user/api/v0/swagger-ui.html`.

## Configuration

All configuration is in `user-api-web/src/main/resources/application.yml`. Key environment variables:

| Variable | Default | Description |
|---|---|---|
| `PORT` | `8080` | Server port. Actuator listens separately on `7980`. |
| `MONGODB_URI` | _(required)_ | MongoDB connection |
| `MONGODB_DATABASE` | _(required)_ | Database name |
| `DRACOLICH_JWT_PRIVATE_KEY` | `classpath:keys/ec-private.pem` | ES384 private key path (this is the **only** service that gets it) |
| `DRACOLICH_JWT_PUBLIC_KEY` | `classpath:keys/ec-public.pem` | ES384 public key path |
| `JWT_ACCESS_EXPIRATION` | `900` | Access token TTL (seconds) |
| `JWT_REFRESH_EXPIRATION` | `604800` | Refresh token TTL (seconds) |
| `JWT_CONFIRMATION_EXPIRATION` | `86400` | Email confirmation token TTL (seconds) |
| `MAIL_HOST` | _(empty)_ | SMTP host |
| `MAIL_PORT` | `587` | SMTP port |
| `MAIL_USERNAME` | _(empty)_ | SMTP username |
| `MAIL_PASSWORD` | _(empty)_ | SMTP password |
| `MAIL_FROM` | `no-reply@dracolich.app` | From address on confirmation email |
| `CONFIRMATION_URL` | `https://dev.dracolich.app/dracolich/user/api/v0/auth/confirm` | Email confirmation link base URL |
| `PASSWORD_RESET_URL` | `https://dev.dracolich.app/reset-password` | The app's "Choose a new password" screen; the emailed link adds `?token=` |
| `PASSWORD_RESET_LIFETIME` | `PT30M` | How long a reset link works |
| `ACCOUNT_EMAIL_WAIT` | `PT1M` | Least time between two emails of one kind to one account |
| `ACCOUNT_EMAILS_PER_DAY` | `5` | Most emails of one kind to one account in a day |
| `UNCONFIRMED_ACCOUNT_LIFETIME` | `P7D` | An account still unconfirmed this long after it was made is removed |
| `CORS_ALLOWED_ORIGINS` | _(empty)_ | Allowed CORS origins |

## Key Generation

Generate an ES384 (ECDSA P-384) key pair:

```bash
openssl ecparam -genkey -name secp384r1 -noout -out ec-private.pem
openssl ec -in ec-private.pem -pubout -out ec-public.pem
```

For cross-service token verification, distribute `ec-public.pem` to the other services
(mtg-library-api, ai-api, mtg-deck-builder-api), which verify with forge's `EcPublicKeyJwtValidator`.
**Only user-api ever gets the private key** — never copy it into another repo or image.

## API Endpoints

Base path: `/dracolich/user/api/v0/`

All responses are wrapped in the standard `DmdResponse` envelope:

```json
{
  "success": true,
  "httpStatus": "OK",
  "message": "Request processed successfully",
  "payload": { ... },
  "errors": null
}
```

---

### POST `/auth/register`

Creates a new user account and sends a confirmation email.

**Request:**

```json
{
  "email": "player@example.com",
  "username": "playerOne",
  "password": "securePassword123",
  "displayName": "Player One"
}
```

**Success (201):**

```json
{
  "success": true,
  "httpStatus": "OK",
  "message": "Request processed successfully",
  "payload": "Registration successful. Please check your email to confirm your account.",
  "errors": null
}
```

**Errors:**

| Status | Code | Condition |
|---|---|---|
| 400 | DMD019 | Invalid email address |
| 400 | DMD018 | Password shorter than 8 characters |
| 400 | DMD013 | Blank username |
| 409 | DMD012 | Email already registered |
| 409 | DMD013 | Username already taken |

---

### GET `/auth/confirm?token={token}`

Activates a user account using the token from the confirmation email.

**Parameters:**

| Name | Type | Description |
|---|---|---|
| `token` | query string | JWT confirmation token from email |

**Success (200):**

```json
{
  "success": true,
  "httpStatus": "OK",
  "message": "Request processed successfully",
  "payload": "Account confirmed successfully.",
  "errors": null
}
```

**Errors:**

| Status | Code | Condition |
|---|---|---|
| 400 | DMD014 | Invalid, expired, or already-used token |

---

### POST `/auth/login`

Authenticates a user and returns JWT tokens.

**Request:**

```json
{
  "username": "playerOne",
  "password": "securePassword123"
}
```

**Success (200):**

```json
{
  "success": true,
  "httpStatus": "OK",
  "message": "Request processed successfully",
  "payload": {
    "accessToken": "eyJhbGciOiJFUzM4NCIs...",
    "refreshToken": "dGhpcyBpcyBhIHJlZnJlc2ggdG9rZW4...",
    "expiresIn": 900
  },
  "errors": null
}
```

**Access token claims:**

```json
{
  "sub": "user-id",
  "username": "playerOne",
  "accessLevel": "COMMON_USER",
  "iat": 1711234567,
  "exp": 1711235467
}
```

**Errors:**

| Status | Code | Condition |
|---|---|---|
| 401 | DMD016 | Invalid username or password |
| 403 | DMD015 | Account not active (PENDING, SUSPENDED, DELETED) |

---

### POST `/auth/refresh`

Issues a new access token using a valid refresh token.

**Request:**

```json
{
  "refreshToken": "dGhpcyBpcyBhIHJlZnJlc2ggdG9rZW4..."
}
```

**Success (200):**

```json
{
  "success": true,
  "httpStatus": "OK",
  "message": "Request processed successfully",
  "payload": {
    "accessToken": "eyJhbGciOiJFUzM4NCIs...",
    "refreshToken": "bmV3IHJlZnJlc2ggdG9rZW4...",
    "expiresIn": 900
  },
  "errors": null
}
```

**Errors:**

| Status | Code | Condition |
|---|---|---|
| 401 | DMD017 | Invalid, expired, or revoked refresh token |

---

### POST `/auth/logout`

Revokes a refresh token.

**Request:**

```json
{
  "refreshToken": "dGhpcyBpcyBhIHJlZnJlc2ggdG9rZW4..."
}
```

**Success (200):**

```json
{
  "success": true,
  "httpStatus": "OK",
  "message": "Request processed successfully",
  "payload": "Logged out successfully.",
  "errors": null
}
```

---

### GET `/users/me`

The signed-in player's own account. Send the access token as `Authorization: Bearer <token>`. The
account is read from the player in the token: the call takes no id, so no player can read another's.
It never returns a password hash or a token.

**Success (200):**

```json
{
  "success": true,
  "httpStatus": "OK",
  "message": "Request processed successfully",
  "payload": {
    "id": "665f1c2e8b3a4d0012ab34cd",
    "username": "jace",
    "email": "jace@example.com",
    "accountStatus": "ACTIVE",
    "createdAt": "2026-11-01T10:00:00Z"
  },
  "errors": null
}
```

**401:** no access token, or one that isn't valid. **404 (`DMD009`):** a valid token whose account no
longer exists.

---

### Passwords and the confirmation email

| Call | Body | Answer |
|---|---|---|
| `POST /auth/password/forgot` | `{"email"}` | Always 200 with the same sentence. An active account is emailed a reset link |
| `POST /auth/password/reset` | `{"token", "password"}` | 200. 400 `DMD052` for an unknown, used or expired link, `DMD018` for a refused password (which doesn't use the link up) |
| `POST /auth/confirm/resend` | `{"email"}` | Always 200 with the same sentence. An unconfirmed account is emailed a new link |
| `PUT /users/me/password` | `{"currentPassword", "newPassword"}`, with the access token | 200 with new tokens for this device. 400 `DMD053` for a wrong current password, `DMD018` for a refused new one. 401 without a token |

- **The same answer and time for any address.** Forgot and resend answer before looking the address up.
  The lookup and the email happen afterwards, in the background; a failure is only logged.
- **A reset or a change ends every session:** every refresh token is deleted and an email says so. An
  access token already issued works until it expires (15 minutes by default).
- **Reset links** work once. Only their SHA-256 hash is stored, in `password_resets`.
- **Email limits** are per account and kind, in `email_limits`.
- **Passwords** are 8 characters to 72 bytes (BCrypt's limit) and not in `passwords/common.txt`.
- **Confirming** an account that is already confirmed is 409 `DMD051`.
- **Unconfirmed accounts** are removed by a partial TTL index on `users`, which covers only
  `PENDING_CONFIRMATION`, so a confirmed account is never removed.

---

## Using the Access Token

Include the access token in the `Authorization` header for protected endpoints across all Dracolich services:

```
Authorization: Bearer eyJhbGciOiJFUzM4NCIs...
```

**Unauthenticated request (401):**

```json
{
  "success": false,
  "httpStatus": "UNAUTHORIZED",
  "message": "Authentication required.",
  "payload": null,
  "errors": null
}
```

## Access Levels

| Level | Description |
|---|---|
| `ADMIN` | Full access to all endpoints |
| `COMMON_USER` | Access to public endpoints |
| `DEV_USER` | GET, POST, and authorized deletes (user and custom character data) |

## Error Codes

| Code | Message |
|---|---|
| DMD012 | Email address already registered |
| DMD013 | Username already taken |
| DMD014 | Invalid or expired confirmation token |
| DMD015 | Account is not active. Current status: %s |
| DMD016 | Invalid username or password |
| DMD017 | Invalid or expired refresh token |
| DMD018 | Password does not meet minimum requirements |
| DMD019 | Email address is not valid |
| DMD020 | Failed to send confirmation email |
| DMD051 | This account is already confirmed |
| DMD052 | The password reset link is unknown, used or expired |
| DMD053 | The current password is wrong |

## Running Tests

```bash
mvn test -s ~/.m2/settings-personal.xml
```

`AuthFlowTest` starts the whole service on a real port, with an embedded MongoDB, mail that is captured
and never sent, and keys made for the run: register, confirm, log in, refresh, log out. The first run
downloads the MongoDB binary into `~/.embedmongo`.

---

Part of the [Dracolich](https://github.com/orgs/Ixian-Works/repositories?q=dracolich) platform. For the
cross-repo picture — service topology, release pipeline, shared conventions — see the workspace guide
at `~/Dev/Dracolich/CLAUDE.md`.
