package dm.dracolich.user.web.controller;

import dm.dracolich.user.dto.auth.AuthResponse;
import dm.dracolich.user.dto.auth.ChangePasswordRequest;
import dm.dracolich.user.dto.auth.ForgotPasswordRequest;
import dm.dracolich.user.dto.auth.ResendConfirmationRequest;
import dm.dracolich.user.dto.auth.ResetPasswordRequest;
import dm.dracolich.user.web.service.PasswordService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * Passwords and the confirmation email. Changing a password is under {@code /users/me} and not
 * {@code /auth}, because the security chain ignores the access token on {@code /auth/**}.
 */
@RestController
@Tag(name = "Passwords")
@RequiredArgsConstructor
public class PasswordController {

    private final PasswordService passwords;

    @Operation(summary = "Forgot password", description = "Emails a link to choose a new password, if the address has an active account. The answer and its timing are the same either way.")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "Always, whether or not the address has an account"))
    @PostMapping(path = "/auth/password/forgot", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<String> forgot(@RequestBody ForgotPasswordRequest request) {
        return passwords.forgot(request.email());
    }

    @Operation(summary = "Reset password", description = "Sets a new password with the token from the emailed link. The link works once. Every device is signed out.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Password changed"),
            @ApiResponse(responseCode = "400", description = "The link is unknown, used or expired (DMD052), or the password breaks a rule (DMD018); a refused password doesn't use up the link")
    })
    @PostMapping(path = "/auth/password/reset", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<String> reset(@RequestBody ResetPasswordRequest request) {
        return passwords.reset(request);
    }

    @Operation(summary = "Send the confirmation email again", description = "Emails a new confirmation link, if the address has an unconfirmed account. The answer and its timing are the same either way.")
    @ApiResponses(@ApiResponse(responseCode = "200", description = "Always, whether or not the address has an account"))
    @PostMapping(path = "/auth/confirm/resend", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<String> resendConfirmation(@RequestBody ResendConfirmationRequest request) {
        return passwords.resendConfirmation(request.email());
    }

    @Operation(summary = "Change password", description = "Changes the signed-in player's password. Every session ends; the answer holds new tokens for this device.")
    @ApiResponses(value = {
            @ApiResponse(responseCode = "200", description = "Password changed, with new tokens"),
            @ApiResponse(responseCode = "400", description = "The current password is wrong (DMD053), or the new one breaks a rule (DMD018)"),
            @ApiResponse(responseCode = "401", description = "No valid access token")
    })
    @PutMapping(path = "/users/me/password", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public Mono<AuthResponse> change(@RequestBody ChangePasswordRequest request) {
        return passwords.change(request);
    }
}
