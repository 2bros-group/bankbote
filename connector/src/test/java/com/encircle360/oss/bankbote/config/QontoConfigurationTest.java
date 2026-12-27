package com.encircle360.oss.bankbote.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.encircle360.oss.bankbote.config.BankboteProperties.Account;
import com.encircle360.oss.bankbote.config.BankboteProperties.Hibiscus;
import com.encircle360.oss.bankbote.config.BankboteProperties.Merchant;
import com.encircle360.oss.bankbote.config.BankboteProperties.Organization;
import com.encircle360.oss.bankbote.config.BankboteProperties.PayPal;
import com.encircle360.oss.bankbote.config.BankboteProperties.Qonto;
import com.encircle360.oss.bankbote.config.BankboteProperties.Statements;
import com.encircle360.oss.bankbote.config.BankboteProperties.Target;
import com.encircle360.oss.bankbote.delivery.RunCoordinator;
import com.encircle360.oss.bankbote.qonto.QontoClient;
import com.encircle360.oss.bankbote.testing.TestCertificate;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.util.unit.DataSize;

/** The configuration of Qonto organizations as sources, its start checks and its binding. */
class QontoConfigurationTest {

  static final String A1 = "DE17123456780000000001";
  static final String A2 = "DE87123456780000000002";
  static final String M1 = "AB2CDEFGH3JMN";
  private static final Clock CLOCK =
      Clock.fixed(Instant.parse("2026-11-27T09:00:00Z"), ZoneId.of("Europe/Berlin"));
  private static final Duration TEN = Duration.ofSeconds(10);

  @TempDir Path dir;
  private Path pem;
  private Path file;

  @BeforeEach
  void files() throws IOException {
    pem = TestCertificate.create(dir, "hibiscus").pem();
    file = Files.writeString(dir.resolve("secret"), "x");
  }

  private Hibiscus hibiscus() {
    return new Hibiscus(URI.create("https://127.0.0.1:8080"), pem, "admin", file, TEN, TEN);
  }

  private Organization organization(String name) {
    return new Organization(name, file, file);
  }

  private Qonto qonto(URI url, Path authorities, Organization... organizations) {
    return new Qonto(url, authorities, List.of(organizations), TEN, TEN, TEN);
  }

  private Qonto qonto(Organization... organizations) {
    return qonto(QontoClient.PRODUCTION, null, organizations);
  }

  private BankboteProperties properties(
      Hibiscus hibiscus,
      PayPal paypal,
      Qonto qonto,
      List<Account> accounts,
      Statements statements) {
    return new BankboteProperties(
        14,
        null,
        "Europe/Berlin",
        "-",
        Duration.ZERO,
        hibiscus,
        List.of(
            new Target(
                "company-a",
                URI.create("https://erp-a.example.com"),
                file,
                file,
                null,
                false,
                TEN,
                TEN)),
        accounts,
        statements,
        paypal,
        qonto);
  }

  private BankboteProperties properties(Qonto qonto) {
    return properties(null, null, qonto, List.of(new Account(A1, "company-a")), null);
  }

  private List<String> problems(BankboteProperties properties) {
    return ConfigurationCheck.problems(properties, CLOCK);
  }

  @Test
  void acceptsQontoAloneAndBesideHibiscusAndPayPal() {
    Qonto qonto = qonto(organization("company-a"), organization("company-b"));
    PayPal paypal =
        new PayPal(
            URI.create("https://api-m.sandbox.paypal.com"),
            null,
            List.of(new Merchant(M1, file, file)),
            TEN,
            TEN,
            TEN,
            "enforce");
    List<Account> accounts =
        List.of(
            new Account(A1, "company-a"),
            new Account(A2, "company-a"),
            new Account(null, M1, "EUR", "company-a"));

    assertThat(problems(properties(qonto))).isEmpty();
    assertThat(problems(properties(hibiscus(), null, qonto, accounts.subList(0, 2), null)))
        .isEmpty();
    assertThat(problems(properties(null, paypal, qonto, accounts, null))).isEmpty();
    assertThat(problems(properties(hibiscus(), paypal, qonto, accounts, null))).isEmpty();
  }

  @Test
  void anAccountWithIbanNeedsHibiscusServerOrQontoAndTheStatementsNeedHibiscusServer()
      throws IOException {
    Path statements = Files.createDirectory(dir.resolve("statements"));

    assertThat(
            problems(
                properties(
                    null,
                    null,
                    qonto(organization("company-a")),
                    List.of(new Account(A1, "company-a")),
                    new Statements(
                        statements,
                        "Home/Kontoauszüge",
                        DataSize.ofMegabytes(20),
                        List.of("pdf")))))
        .containsExactly("bankbote.statements needs bankbote.hibiscus");
    assertThat(problems(properties(null, null, null, List.of(new Account(A1, "company-a")), null)))
        .containsExactly("bankbote.hibiscus is missing");
  }

  @Test
  void acceptsAnotherHostOnlyWithOwnAuthoritiesAndNeverPlainHttpOrAPath() throws IOException {
    Path authority = TestCertificate.create(dir, "authority").pem();
    Organization organization = organization("company-a");

    assertThat(
            problems(
                properties(qonto(URI.create("https://qonto.example.com"), null, organization))))
        .containsExactly(
            "bankbote.qonto.url must be https://thirdparty.qonto.com unless"
                + " bankbote.qonto.certificate-authorities is set");
    assertThat(
            problems(
                properties(
                    qonto(
                        URI.create("https://thirdparty-sandbox.staging.qonto.co"),
                        null,
                        organization))))
        .containsExactly(
            "bankbote.qonto.url must be https://thirdparty.qonto.com unless"
                + " bankbote.qonto.certificate-authorities is set");
    assertThat(
            problems(
                properties(qonto(URI.create("https://127.0.0.1:8443"), authority, organization))))
        .isEmpty();
    assertThat(
            problems(
                properties(qonto(URI.create("https://thirdparty.qonto.com/"), null, organization))))
        .isEmpty();
    assertThat(
            problems(
                properties(
                    qonto(
                        URI.create("http://127.0.0.1:8443/v2?x=1"),
                        dir.resolve("missing.pem"),
                        organization))))
        .containsExactly(
            "bankbote.qonto.url must use https",
            "bankbote.qonto.url must not carry user info, a query or a fragment",
            "bankbote.qonto.url must not carry a path",
            "bankbote.qonto.certificate-authorities: certificate file "
                + dir.resolve("missing.pem")
                + " cannot be read");
    assertThat(problems(properties(qonto((URI) null, null, organization))))
        .containsExactly("bankbote.qonto.url is missing");
  }

  @Test
  void refusesQontoWithoutOrganizationsAndBrokenOrganizations() {
    assertThat(problems(properties(qonto())))
        .containsExactly("bankbote.qonto.organizations is empty");
    assertThat(problems(properties(new Qonto(QontoClient.PRODUCTION, null, null, TEN, TEN, null))))
        .containsExactly(
            "bankbote.qonto.organizations is empty",
            "bankbote.qonto.rate-limit-wait must not be negative");

    Qonto broken =
        new Qonto(
            QontoClient.PRODUCTION,
            null,
            List.of(
                organization("company-a"),
                organization("company-a"),
                organization("Company B"),
                new Organization(null, dir.resolve("none"), null),
                organization("x".repeat(64)),
                organization("company-b")),
            Duration.ZERO,
            null,
            Duration.ofSeconds(-1));

    assertThat(problems(properties(broken)))
        .containsExactly(
            "bankbote.qonto.organizations[2].name must be 1 to 63 lowercase letters, digits or"
                + " dashes",
            "bankbote.qonto.organizations[3].name must be 1 to 63 lowercase letters, digits or"
                + " dashes",
            "bankbote.qonto.organizations[3].login-file: secret file "
                + dir.resolve("none")
                + " cannot be read",
            "bankbote.qonto.organizations[3].secret-key-file: no secret file configured",
            "bankbote.qonto.organizations[4].name must be 1 to 63 lowercase letters, digits or"
                + " dashes",
            "bankbote.qonto.organizations: the name company-a is used 2 times",
            "bankbote.qonto.connect-timeout must be positive",
            "bankbote.qonto.request-timeout must be positive",
            "bankbote.qonto.rate-limit-wait must not be negative");
  }

  @Test
  void buildsTheCoordinatorWithQontoAloneAndBesideHibiscus() throws IOException {
    Path authority = TestCertificate.create(dir, "authority").pem();
    BankboteProperties alone =
        properties(qonto(URI.create("https://127.0.0.1:1"), authority, organization("company-a")));
    BankboteProperties beside =
        properties(
            hibiscus(),
            null,
            qonto(organization("company-a"), organization("company-b")),
            List.of(new Account(A1, "company-a"), new Account(A2, "company-a")),
            null);

    try (RunCoordinator first = new BankboteConfiguration().runCoordinator(alone);
        RunCoordinator second = new BankboteConfiguration().runCoordinator(beside)) {
      assertThat(first.running()).isFalse();
      assertThat(second.running()).isFalse();
    }
  }

  private static BankboteProperties bind(Map<String, Object> environment) {
    return new Binder(
            ConfigurationPropertySources.from(
                new SystemEnvironmentPropertySource(
                    StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, environment)))
        .bind("bankbote", BankboteProperties.class)
        .get();
  }

  @Test
  void bindsOrganizationsFromEnvironmentVariablesWithTheirDefaults() {
    BankboteProperties properties =
        bind(
            Map.of(
                "BANKBOTE_QONTO_ORGANIZATIONS_0_NAME", "company-a",
                "BANKBOTE_QONTO_ORGANIZATIONS_0_LOGIN_FILE", "/run/secrets/qonto-a/login",
                "BANKBOTE_QONTO_ORGANIZATIONS_0_SECRET_KEY_FILE", "/run/secrets/qonto-a/secret-key",
                "BANKBOTE_QONTO_ORGANIZATIONS_1_NAME", "company-b",
                "BANKBOTE_QONTO_ORGANIZATIONS_1_LOGIN_FILE", "/run/secrets/qonto-b/login",
                "BANKBOTE_QONTO_ORGANIZATIONS_1_SECRET_KEY_FILE", "/run/secrets/qonto-b/secret-key",
                "BANKBOTE_ACCOUNTS_0_IBAN", A1,
                "BANKBOTE_ACCOUNTS_0_TARGET", "company-a"));
    BankboteProperties none = bind(Map.of("BANKBOTE_LOOKBACK_DAYS", "7"));

    assertThat(properties.qonto())
        .isEqualTo(
            new Qonto(
                URI.create("https://thirdparty.qonto.com"),
                null,
                List.of(
                    new Organization(
                        "company-a",
                        Path.of("/run/secrets/qonto-a/login"),
                        Path.of("/run/secrets/qonto-a/secret-key")),
                    new Organization(
                        "company-b",
                        Path.of("/run/secrets/qonto-b/login"),
                        Path.of("/run/secrets/qonto-b/secret-key"))),
                Duration.ofSeconds(10),
                Duration.ofSeconds(60),
                Duration.ofSeconds(60)));
    assertThat(properties.hibiscus()).isNull();
    assertThat(properties.paypal()).isNull();
    assertThat(none.qonto()).isNull();
  }

  @Test
  void theConfigurationWithoutQontoHasNone() {
    BankboteProperties properties =
        new BankboteProperties(
            14,
            null,
            "Europe/Berlin",
            "-",
            Duration.ZERO,
            hibiscus(),
            List.of(),
            List.of(),
            null,
            null);

    assertThat(properties.qonto()).isNull();
  }
}
