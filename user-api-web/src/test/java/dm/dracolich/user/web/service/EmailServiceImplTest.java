package dm.dracolich.user.web.service;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class EmailServiceImplTest {

    private final JavaMailSender sender = mock(JavaMailSender.class);
    private final EmailServiceImpl emails = new EmailServiceImpl(sender);

    @Test
    void theResetEmailHasTheDesignsWordsAndTheLink() {
        ReflectionTestUtils.setField(emails, "passwordResetUrl", "https://app.test/reset-password");

        emails.sendPasswordResetEmail("jace@example.com", "tok", Duration.ofMinutes(30)).block(Duration.ofSeconds(5));

        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(sent.capture());
        assertThat(sent.getValue().getSubject()).isEqualTo("Reset your Dracolich password");
        assertThat(sent.getValue().getText()).contains("Choose a new password", "https://app.test/reset-password?token=tok",
                "lasts 30 minutes", "If you didn't ask for this, ignore this email. Your password stays as it is.");
    }

    @Test
    void theChangedEmailSaysEveryDeviceWasSignedOut() {
        emails.sendPasswordChangedEmail("jace@example.com").block(Duration.ofSeconds(5));

        ArgumentCaptor<SimpleMailMessage> sent = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(sender).send(sent.capture());
        assertThat(sent.getValue().getText()).contains("was changed, and every device was signed out");
    }

    @Test
    void aLifetimeInWords() {
        assertThat(EmailServiceImpl.inWords(Duration.ofHours(1))).isEqualTo("1 hour");
        assertThat(EmailServiceImpl.inWords(Duration.ofMinutes(90))).isEqualTo("90 minutes");
    }
}
