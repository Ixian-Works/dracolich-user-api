package dm.dracolich.user.web.service;

import dm.dracolich.user.dto.auth.AuthResponse;
import dm.dracolich.user.dto.auth.ChangePasswordRequest;
import dm.dracolich.user.dto.auth.ResetPasswordRequest;
import reactor.core.publisher.Mono;

public interface PasswordService {
    /** Emails a reset link if the address has an active account. The same answer either way. */
    Mono<String> forgot(String email);

    /** Sets a new password from an emailed link, once, and signs every device out. */
    Mono<String> reset(ResetPasswordRequest request);

    /** Emails a new confirmation link if the address has an unconfirmed account. The same answer either way. */
    Mono<String> resendConfirmation(String email);

    /** Changes the signed-in player's password, signs every device out, and signs this one back in. */
    Mono<AuthResponse> change(ChangePasswordRequest request);
}
