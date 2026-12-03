package dm.dracolich.user.web.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/** How long account links and unconfirmed accounts last, and how often an account email can be asked for. */
@Configuration
@ConfigurationProperties(prefix = "app.accounts")
@Getter
@Setter
public class AccountSettings {

    /** How long an emailed password reset link works. */
    private Duration resetLinkLifetime = Duration.ofMinutes(30);

    /** The least time between two emails of one kind to one account. */
    private Duration emailWait = Duration.ofMinutes(1);

    /** The most emails of one kind to one account in a day. */
    private int emailsPerDay = 5;

    /** An account still unconfirmed this long after it was made is removed. */
    private Duration unconfirmedLifetime = Duration.ofDays(7);
}
