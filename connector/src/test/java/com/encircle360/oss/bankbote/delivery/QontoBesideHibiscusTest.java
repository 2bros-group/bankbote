package com.encircle360.oss.bankbote.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import com.encircle360.oss.bankbote.account.AccountKey;
import com.encircle360.oss.bankbote.account.AccountNumber;
import com.encircle360.oss.bankbote.account.Iban;
import com.encircle360.oss.bankbote.erpnext.ErpNextClient;
import com.encircle360.oss.bankbote.qonto.QontoClient;
import com.encircle360.oss.bankbote.qonto.QontoSource;
import com.encircle360.oss.bankbote.secret.Secret;
import com.encircle360.oss.bankbote.source.SourceIdentity;
import com.encircle360.oss.bankbote.source.SourceTransaction;
import com.encircle360.oss.bankbote.testing.FakeErpNext;
import com.encircle360.oss.bankbote.testing.FakeQonto;
import com.encircle360.oss.bankbote.testing.FakeSource;
import com.encircle360.oss.bankbote.tls.TlsContexts;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;

/**
 * A run over a source of banks, as Hibiscus Server is one, and a Qonto organization: both know
 * their accounts by IBAN, so which one holds an account shows only when both answer.
 */
@ExtendWith(OutputCaptureExtension.class)
class QontoBesideHibiscusTest {

  static final String A1 = "DE17123456780000000001";
  static final String A2 = "DE87123456780000000002";
  static final String W1 = "WALLET:ABCDEFGHJKLMN:EUR";
  static final String LOGIN = "example-gmbh-1234";
  static final String SECRET_KEY = "test-secret-key-Kx42";
  static final String ACCOUNT = "018f71db-c635-78b5-b90a-ea05de98c2bf";
  static final String T1 = "df346899-3595-421a-8b26-000000000001";
  static final LocalDate FROM = LocalDate.of(2026, 11, 13);
  private static final ZoneId BERLIN = ZoneId.of("Europe/Berlin");
  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-27T09:00:00Z"), BERLIN);

  @TempDir Path dir;
  private final List<AutoCloseable> closeables = new ArrayList<>();
  private final FakeSource banks = new FakeSource().holdingOnly(AccountKey.Kind.IBAN);
  private final FakeSource wallet = new FakeSource().holdingOnly(AccountKey.Kind.ACCOUNT_NUMBER);
  private FakeQonto qonto;

  @BeforeEach
  void start() {
    qonto = new FakeQonto(dir, LOGIN, SECRET_KEY);
    closeables.add(qonto);
  }

  @AfterEach
  void close() throws Exception {
    for (AutoCloseable closeable : closeables) {
      closeable.close();
    }
  }

  private Secret secret(String name, String value) {
    try {
      return Secret.fromFile(Files.writeString(dir.resolve(name), value));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private FakeErpNext erp(String name) {
    FakeErpNext erp = new FakeErpNext("key-" + name, "secret-" + name);
    closeables.add(erp);
    return erp;
  }

  private ErpNextClient client(String name, FakeErpNext erp) {
    return new ErpNextClient(
        name,
        erp.server().uri(),
        secret(name + ".key", "key-" + name),
        secret(name + ".secret", "secret-" + name),
        TlsContexts.system(),
        Duration.ofSeconds(5),
        Duration.ofSeconds(5));
  }

  private Delivery delivery(String secretKey, List<Route> routes, ErpNextClient... clients) {
    QontoClient client =
        new QontoClient(
            "company-b",
            qonto.server().uri(),
            secret("login", LOGIN),
            secret("secret-key", secretKey),
            TlsContexts.trustingAuthorities(qonto.certificate()),
            Duration.ofSeconds(5),
            Duration.ofSeconds(5),
            Duration.ZERO);
    return new Delivery(
        List.of(
            new Delivery.Source("hibiscus", banks),
            new Delivery.Source("qonto-company-b", new QontoSource(client, BERLIN, CLOCK)),
            new Delivery.Source("wallet", wallet)),
        routes,
        List.of(clients),
        CLOCK);
  }

  private static Route iban(String iban, String target) {
    return new Route(Iban.parse(iban), target);
  }

  private static AccountReport account(RunReport report, String masked) {
    return report.targets().stream()
        .flatMap(t -> t.accounts().stream())
        .filter(a -> a.account().equals(masked))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void deliversTheAccountOfEachSourceToItsOwnTargetAndASecondRunDeliversNothing(
      CapturedOutput output) {
    FakeErpNext a = erp("a").bankAccount("Main - A", A1, true);
    FakeErpNext b = erp("b").bankAccount("Qonto - B", A2, true);
    banks.account("1", A1).booked("1", "11", "2026-11-20", "-10.00");
    qonto.account(ACCOUNT, A2);
    qonto.transaction(ACCOUNT, T1, "2026-11-20T10:00:00Z", 123456, "credit");
    List<Route> routes = List.of(iban(A1, "a"), iban(A2, "b"));

    RunReport report = delivery(SECRET_KEY, routes, client("a", a), client("b", b)).run(FROM);

    assertThat(a.transactions()).hasSize(1);
    assertThat(b.transactions()).hasSize(1);
    JsonNode row = b.transactions().getFirst();
    assertThat(row.get("bank_account").asString()).isEqualTo("Qonto - B");
    assertThat(row.get("date").asString()).isEqualTo("2026-11-20");
    assertThat(row.get("deposit").decimalValue()).isEqualByComparingTo("1234.56");
    assertThat(row.get("withdrawal").decimalValue()).isZero();
    assertThat(row.get("currency").asString()).isEqualTo("EUR");
    assertThat(row.get("description").asString())
        .isEqualTo("Example invoice 0001\nExample note 0001\nincome");
    assertThat(row.get("reference_number").asString()).isEqualTo("example-gmbh-1234-0001");
    assertThat(row.get("transaction_type").asString()).isEqualTo("income");
    assertThat(row.get("bank_party_name").asString()).isEqualTo("Example Customer 0001");
    assertThat(row.get("bank_party_iban").asString()).isEqualTo("DE60123456780000000003");
    assertThat(row.get("transaction_id").asString())
        .isEqualTo(
            TransactionIds.transactionId(
                Iban.parse(A2),
                new SourceTransaction(
                    "1",
                    LocalDate.of(2026, 11, 20),
                    null,
                    new BigDecimal("1234.56"),
                    false,
                    "",
                    "",
                    "",
                    "",
                    "",
                    "",
                    new SourceIdentity(LocalDate.of(2026, 11, 19), T1, "m")),
                1))
        .startsWith("b1-p-");
    assertThat(report.successful()).isTrue();
    assertThat(report.sources())
        .extracting(SourceReport::name, SourceReport::accounts, SourceReport::error)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple("hibiscus", 1, null),
            org.assertj.core.groups.Tuple.tuple("qonto-company-b", 1, null),
            org.assertj.core.groups.Tuple.tuple("wallet", 0, null));
    assertThat(account(report, "DE87…0002").delivered()).isEqualTo(1);

    RunReport second = delivery(SECRET_KEY, routes, client("a", a), client("b", b)).run(FROM);

    assertThat(b.transactions()).hasSize(1);
    assertThat(account(second, "DE87…0002").existing()).isEqualTo(1);
    assertThat(output.getAll())
        .doesNotContain(T1, ACCOUNT, SECRET_KEY, LOGIN, A1, A2, "Example", "1234.56");
  }

  @Test
  void anIbanThatHibiscusAndQontoBothHoldIsDeliveredByNeither() {
    FakeErpNext a = erp("a").bankAccount("Main - A", A1, true);
    banks.account("1", A1).booked("1", "11", "2026-11-20", "-10.00");
    qonto.account(ACCOUNT, A1);
    qonto.transaction(ACCOUNT, T1, "2026-11-20T10:00:00Z", 1000, "debit");

    RunReport report = delivery(SECRET_KEY, List.of(iban(A1, "a")), client("a", a)).run(FROM);

    assertThat(a.transactions()).isEmpty();
    assertThat(account(report, "DE17…0001").error())
        .isEqualTo("the sources hibiscus and qonto-company-b each have an account with this IBAN");
    assertThat(report.successful()).isFalse();
  }

  @Test
  void aQontoOrganizationThatCannotBeReadFailsEveryAccountWithAnIbanAndNoOther() {
    FakeErpNext a =
        erp("a").bankAccount("Main - A", A1, true).bankAccountNo("Wallet - A", W1, true);
    FakeErpNext b = erp("b").bankAccount("Qonto - B", A2, true);
    banks.account("1", A1).booked("1", "11", "2026-11-20", "-10.00");
    wallet
        .accountWithNumber("m1", W1, "EUR")
        .identified("m1", "21", "2026-11-21", "-119.00", "7XY12345AB678901C", "m");
    qonto.account(ACCOUNT, A2);

    RunReport report =
        delivery(
                "another-secret-key",
                List.of(iban(A1, "a"), new Route(AccountNumber.parse(W1), "a"), iban(A2, "b")),
                client("a", a),
                client("b", b))
            .run(FROM);

    assertThat(a.transactions())
        .extracting(doc -> doc.get("bank_account").asString())
        .containsExactly("Wallet - A");
    assertThat(b.transactions()).isEmpty();
    for (String masked : List.of("DE17…0001", "DE87…0002")) {
      assertThat(account(report, masked).error())
          .isEqualTo("the source qonto-company-b could not be read in this run");
    }
    assertThat(report.sourceError())
        .isEqualTo(
            "qonto-company-b: Qonto for organization company-b refused the login and secret key"
                + " (HTTP 401)");
    assertThat(report.successful()).isFalse();
  }

  @Test
  void anAccountWhoseIbanQontoMasksIsNeverDeliveredAndReportedWithoutAKey() {
    FakeErpNext b = erp("b").bankAccount("Qonto - B", A2, true);
    qonto.account(ACCOUNT, "DEXXXXXXXXXXXXXXXXXXXX");
    qonto.transaction(ACCOUNT, T1, "2026-11-20T10:00:00Z", 1000, "credit");

    RunReport report = delivery(SECRET_KEY, List.of(iban(A2, "b")), client("b", b)).run(FROM);

    assertThat(b.transactions()).isEmpty();
    assertThat(account(report, "DE87…0002").error())
        .isEqualTo("no source has an account with this IBAN");
    assertThat(report.unmapped())
        .containsExactly(
            new UnmappedAccount("none", AccountKey.Kind.IBAN, "qonto-company-b", "1", 0));
    assertThat(report.sources().get(1).notes())
        .containsExactly(
            "1 account(s) have no valid IBAN and are not delivered; Qonto masks the IBAN until the"
                + " organization is verified");
  }

  @Test
  void anUnmappedQontoAccountIsReportedByItsMaskedIbanAndItsPosition() {
    FakeErpNext a = erp("a").bankAccount("Main - A", A1, true);
    banks.account("1", A1);
    qonto.account(ACCOUNT, A2);
    qonto.transaction(ACCOUNT, T1, "2026-11-20T10:00:00Z", 1000, "credit");

    RunReport report = delivery(SECRET_KEY, List.of(iban(A1, "a")), client("a", a)).run(FROM);

    assertThat(report.unmapped())
        .containsExactly(
            new UnmappedAccount("DE87…0002", AccountKey.Kind.IBAN, "qonto-company-b", "1", 1));
  }
}
